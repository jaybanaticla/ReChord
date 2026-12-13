package com.music.bitchord.tidal

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.music.bitchord.BuildConfig
import com.music.bitchord.playback.ExternalDeckHost
import com.music.bitchord.playback.PlaybackService
import com.tidal.sdk.eventproducer.EventProducer
import com.tidal.sdk.eventproducer.model.EventsConfig
import com.tidal.sdk.player.Player
import com.tidal.sdk.player.common.model.AssetPresentation
import com.tidal.sdk.player.common.model.AudioQuality
import com.tidal.sdk.player.common.model.MediaProduct
import com.tidal.sdk.player.common.model.ProductType
import com.tidal.sdk.player.playbackengine.model.Event
import com.tidal.sdk.player.playbackengine.model.PlaybackContext
import com.tidal.sdk.player.playbackengine.model.PlaybackState
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** TIDAL's queue and transport, as [TidalSessionPlayer] projects it into the app's player. */
data class TidalNowPlaying(
    val queue: List<TidalTrack> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val error: String? = null,
    /** What TIDAL actually streams for the current track, e.g. "FLAC 16-bit/44.1 kHz". */
    val streamInfo: String? = null,
    /** TIDAL served a 30-second preview instead of the full track. */
    val preview: Boolean = false,
    val previewReason: String? = null,
    /** TIDAL's asset presentation for the current track: FULL or PREVIEW. */
    val presentation: String? = null,
) {
    val current: TidalTrack? get() = queue.getOrNull(index)
    val hasNext: Boolean get() = index in 0 until queue.lastIndex
    val hasPrevious: Boolean get() = index > 0
}

/**
 * The playback path for TIDAL tracks.
 *
 * Audio is played only by the official TIDAL Player (TIDAL Developer Terms I.3): ReChord
 * hands it a [MediaProduct] id and never sees a stream URL, so none of ReChord's own audio
 * pipeline — EQ, AutoMix, bit-perfect USB output, downloads, cache, Cast — touches TIDAL
 * audio (see [TidalUnsupported]). The Player's engine runs on its own Media3 1.5 copy; see
 * tidal-player-shaded/build.gradle.kts for why.
 *
 * There is no separate TIDAL player UI: [TidalSessionPlayer] is put in front of ReChord's
 * own media session (see ExternalDeck), so the mini player, full player, queue,
 * notification and headset buttons drive TIDAL as they drive any other track, and starting
 * anything else in ReChord hands the session back and pauses TIDAL.
 *
 * Every call into the SDK is guarded: a failure becomes [TidalNowPlaying.error], which the
 * player shows with the underlying exception's class and message, never a crash.
 */
@OptIn(UnstableApi::class)
object TidalPlayback {
    private const val TAG = "TidalPlayback"
    private val guard = CoroutineExceptionHandler { _, t -> fail(t, "TIDAL playback failed") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + guard)
    private val _state = MutableStateFlow(TidalNowPlaying())
    val state: StateFlow<TidalNowPlaying> = _state.asStateFlow()

    private val init = Mutex()
    @Volatile private var player: Player? = null
    private var app: Application? = null
    private var eventsJob: Job? = null
    private var tickJob: Job? = null
    private var deck: TidalSessionPlayer? = null
    private var binder: MediaController? = null

    /** "What: ExceptionClass: message" — release builds strip logcat, so the cause is shown. */
    internal fun describe(what: String, t: Throwable): String {
        var root: Throwable = t
        while (root.cause != null && root.cause !== root) root = root.cause!!
        val top = t.javaClass.simpleName + (t.message?.let { ": $it" } ?: "")
        val bottom = if (root !== t) " (cause " + root.javaClass.simpleName + (root.message?.let { ": $it" } ?: "") + ")" else ""
        return "$what — $top$bottom"
    }

    private fun fail(t: Throwable, what: String, toast: Boolean = false) {
        val text = describe(what, t)
        Log.e(TAG, text, t)
        _state.value = _state.value.copy(playing = false, buffering = false, error = text)
        if (toast) app?.let { Toast.makeText(it, text, Toast.LENGTH_LONG).show() }
    }

    /** Builds the TIDAL Player once, off the main thread (it opens databases and threads). */
    private suspend fun ensurePlayer(application: Application): Player {
        player?.let { return it }
        return init.withLock {
            player ?: withContext(Dispatchers.IO) {
                val auth = TidalAccount.sdk(application)
                val events = EventProducer.getInstance(
                    auth.credentialsProvider,
                    EventsConfig(
                        maxDiskUsageBytes = 2_000_000,
                        blockedConsentCategories = emptySet(),
                        appVersion = "rechord-" + BuildConfig.VERSION_NAME,
                    ),
                    application,
                    CoroutineScope(SupervisorJob() + Dispatchers.IO),
                ).eventSender
                Player(
                    application = application,
                    credentialsProvider = auth.credentialsProvider,
                    eventSender = events,
                    version = BuildConfig.VERSION_NAME,
                ).also { applyQuality(it, MusicProviders.tidalQuality) } // also builds the engine here, off main
            }.also { p ->
                player = p
                eventsJob = scope.launch { p.playbackEngine.events.collect { runCatching { onEvent(it) }.onFailure { t -> fail(t, "TIDAL playback failed") } } }
                tickJob = scope.launch {
                    while (isActive) {
                        val s = _state.value
                        if (s.playing) {
                            runCatching { p.playbackEngine.assetPosition }.getOrNull()?.let {
                                _state.value = _state.value.copy(positionMs = (it * 1000).toLong())
                            }
                        }
                        delay(1000)
                    }
                }
            }
        }
    }

    private fun onEvent(e: Event) {
        val s = _state.value
        _state.value = when (e) {
            is Event.PlaybackStateChange -> s.copy(
                playing = e.playbackState == PlaybackState.PLAYING,
                buffering = e.playbackState == PlaybackState.STALLED,
                error = if (e.playbackState == PlaybackState.PLAYING) null else s.error,
            )
            is Event.MediaProductTransition -> {
                val id = e.mediaProduct.productId
                val i = s.queue.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: s.index
                s.queue.getOrNull(i)?.let { MusicProviders.lastTidalTrackId = it.id }
                val c = e.playbackContext
                val track = c as? PlaybackContext.Track
                val preview = c.assetPresentation == AssetPresentation.PREVIEW
                if (preview) notePreview(track?.previewReason?.name)
                s.copy(
                    index = i,
                    positionMs = 0,
                    streamInfo = track?.let { streamInfo(it.audioQuality?.name, it.audioCodec, it.audioBitDepth, it.audioSampleRate, it.audioBitRate) },
                    preview = preview,
                    previewReason = track?.previewReason?.name,
                    presentation = c.assetPresentation.name,
                ).also(::queueNext)
            }
            is Event.MediaProductEnded -> if (!s.hasNext) s.copy(playing = false) else s
            is Event.Error -> s.copy(playing = false, buffering = false, error = errorText(e))
            else -> s
        }
    }

    internal fun errorText(e: Event.Error): String = when (e) {
        is Event.Error.ContentNotAvailableForSubscription -> "This track needs a TIDAL subscription."
        is Event.Error.ContentNotAvailableInLocation -> "This track isn't available in your country."
        is Event.Error.NotAllowed -> "TIDAL didn't allow this track to play."
        is Event.Error.MonthlyStreamQuotaExceeded -> "TIDAL's streaming limit for this app was reached."
        is Event.Error.Network -> "Network problem — check your connection."
        else -> "TIDAL couldn't play this track (" + e.javaClass.simpleName + ")."
    }

    /** Sets the streaming quality on the Player (both Wi-Fi and mobile data). */
    private fun applyQuality(p: Player, q: TidalQuality) {
        val aq = AudioQuality.valueOf(q.name)
        p.playbackEngine.streamingWifiAudioQuality = aq
        p.playbackEngine.streamingCellularAudioQuality = aq
    }

    /** Changes quality now; the next track (or a replay) streams at it. */
    fun setQuality(q: TidalQuality) {
        MusicProviders.tidalQuality = q
        player?.let { p -> guarded { applyQuality(p, q) } }
    }

    private var previewNoticeShown = false

    /**
     * TIDAL decides whether a track is served in full or as a 30-second PREVIEW. Third-party
     * client IDs currently get previews only (see docs/tidal.md); ReChord does not work around
     * it, it says so once per session.
     */
    private fun notePreview(reason: String?) {
        if (previewNoticeShown) return
        previewNoticeShown = true
        app?.let {
            Toast.makeText(
                it,
                "TIDAL is only allowing a 30-second preview" + (reason?.let { r -> " ($r)" } ?: "") +
                    ". TIDAL limits full-length playback for third-party apps.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /** Plays [tracks] from [startIndex] through the TIDAL Player, in the app's own player. */
    fun play(context: Context, tracks: List<TidalTrack>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val application = context.applicationContext as Application
        app = application
        val index = startIndex.coerceIn(0, tracks.lastIndex)
        _state.value = TidalNowPlaying(queue = tracks, index = index, buffering = true)
        scope.launch {
            showDeck(application)
            val p = try {
                ensurePlayer(application)
            } catch (t: Throwable) {
                fail(t, "TIDAL's player couldn't start", toast = true)
                return@launch
            }
            MusicProviders.lastTidalTrackId = tracks[index].id
            loadAndPlay(p, tracks[index])
            queueNext(_state.value)
        }
    }

    /** Puts TIDAL in front of ReChord's session, binding the playback service first if needed. */
    private fun showDeck(context: Context) {
        val d = deck ?: TidalSessionPlayer().also { deck = it }
        if (ExternalDeckHost.show(d)) return
        runCatching {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            future.addListener({
                binder = runCatching { future.get() }.getOrNull()
                ExternalDeckHost.show(d)
            }, MoreExecutors.directExecutor())
        }.onFailure { Log.w(TAG, "Couldn't reach the playback service", it) }
    }

    private fun loadAndPlay(p: Player, t: TidalTrack) = guarded("TIDAL couldn't play this track") {
        p.playbackEngine.load(product(t))
        p.playbackEngine.play()
    }

    private inline fun guarded(what: String = "TIDAL playback failed", block: () -> Unit) {
        try { block() } catch (t: Throwable) { fail(t, what) }
    }

    private fun queueNext(s: TidalNowPlaying) {
        val next = s.queue.getOrNull(s.index + 1)
        guarded { player?.playbackEngine?.setNext(next?.let(::product)) }
    }

    private fun product(t: TidalTrack) = MediaProduct(ProductType.TRACK, t.id)

    fun pause() = guarded { player?.playbackEngine?.pause() }

    fun resume() {
        val s = _state.value
        val p = player
        val a = app
        if (s.current == null) return
        if (p == null || s.error != null) {
            // After a failure, Play retries the current track from scratch.
            if (a != null) play(a, s.queue, s.index)
            return
        }
        deck?.let { ExternalDeckHost.show(it) }
        guarded { p.playbackEngine.play() }
    }

    fun next() {
        val s = _state.value
        if (!s.hasNext) return
        jumpTo(s.index + 1)
    }

    fun previous() {
        val s = _state.value
        val p = player ?: return
        if (s.positionMs > 3_000 || !s.hasPrevious) guarded { p.playbackEngine.seek(0f) } else jumpTo(s.index - 1)
    }

    fun jumpTo(index: Int) {
        val s = _state.value
        val p = player ?: return
        if (index !in s.queue.indices) return
        _state.value = s.copy(index = index, positionMs = 0, buffering = true, error = null)
        MusicProviders.lastTidalTrackId = s.queue[index].id
        loadAndPlay(p, s.queue[index])
        queueNext(_state.value)
    }

    /** [ms] in milliseconds, which is what the engine's seek takes. */
    fun seekTo(ms: Long) {
        _state.value = _state.value.copy(positionMs = ms)
        guarded { player?.playbackEngine?.seek(ms.toFloat()) }
    }

    /** Queue edits from the app's queue sheet and "Play next" / "Add to queue". */
    fun insert(at: Int, tracks: List<TidalTrack>) {
        if (tracks.isEmpty()) return
        val s = _state.value
        val i = at.coerceIn(0, s.queue.size)
        val q = s.queue.toMutableList().apply { addAll(i, tracks) }
        val idx = if (i <= s.index) s.index + tracks.size else s.index
        _state.value = s.copy(queue = q, index = idx).also(::queueNext)
    }

    fun remove(from: Int, to: Int) {
        val s = _state.value
        val range = from.coerceAtLeast(0) until to.coerceAtMost(s.queue.size)
        if (range.isEmpty() || s.index in range) return
        val q = s.queue.filterIndexed { i, _ -> i !in range }
        val idx = if (s.index >= range.last) s.index - (range.last - range.first + 1) else s.index
        _state.value = s.copy(queue = q, index = idx).also(::queueNext)
    }

    fun move(from: Int, to: Int, newIndex: Int) {
        val s = _state.value
        if (from !in s.queue.indices || to <= from || to > s.queue.size) return
        val current = s.current
        val q = s.queue.toMutableList()
        val moved = (from until to).map { q.removeAt(from) }
        q.addAll(newIndex.coerceIn(0, q.size), moved)
        val idx = if (from <= s.index && s.index < to) newIndex.coerceIn(0, q.size - moved.size) + (s.index - from)
            else q.indexOf(current)
        _state.value = s.copy(queue = q, index = idx).also(::queueNext)
    }

    /** Stops TIDAL playback, gives the session back to ReChord and releases the TIDAL Player. */
    fun stop() {
        scope.launch {
            ExternalDeckHost.leave()
            eventsJob?.cancel(); tickJob?.cancel()
            runCatching { player?.release() }
            player = null
            binder?.release(); binder = null
            _state.value = TidalNowPlaying()
        }
    }
}

/** "FLAC 24-bit/96 kHz", "AAC 320 kbps", or the quality name when TIDAL says little. Pure, unit tested. */
internal fun streamInfo(quality: String?, codec: String?, bitDepth: Int?, sampleRate: Int?, bitRate: Int?): String? {
    val c = codec?.uppercase()?.let { if (it.contains("FLAC")) "FLAC" else if (it.contains("MP4A") || it.contains("AAC")) "AAC" else it }
    val lossless = c == "FLAC" || quality == "LOSSLESS" || quality == "HI_RES_LOSSLESS"
    val detail = if (lossless && bitDepth != null && sampleRate != null) {
        val khz = sampleRate / 1000.0
        " " + bitDepth + "-bit/" + (if (khz % 1.0 == 0.0) khz.toInt().toString() else khz.toString()) + " kHz"
    } else if (!lossless && bitRate != null && bitRate > 0) " " + (bitRate / 1000) + " kbps" else ""
    val name = c ?: quality?.replace('_', ' ')?.lowercase()?.replaceFirstChar { it.uppercase() } ?: return null
    return name + detail
}
