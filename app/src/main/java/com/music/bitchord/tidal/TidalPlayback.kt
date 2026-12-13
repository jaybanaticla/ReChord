package com.music.bitchord.tidal

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.media3.common.Player as Media3Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.music.bitchord.BuildConfig
import com.music.bitchord.playback.PlaybackService
import com.tidal.sdk.eventproducer.EventProducer
import com.tidal.sdk.eventproducer.model.EventsConfig
import com.tidal.sdk.player.Player
import com.tidal.sdk.player.common.model.MediaProduct
import com.tidal.sdk.player.common.model.ProductType
import com.tidal.sdk.player.playbackengine.model.Event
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

/** What the TIDAL now-playing bar and the media session show. */
data class TidalNowPlaying(
    val queue: List<TidalTrack> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val error: String? = null,
) {
    val current: TidalTrack? get() = queue.getOrNull(index)
    val hasNext: Boolean get() = index in 0 until queue.lastIndex
    val hasPrevious: Boolean get() = index > 0
}

/**
 * The dedicated playback path for TIDAL tracks.
 *
 * Audio is played only by the official TIDAL Player (TIDAL Developer Terms I.3): ReChord
 * hands it a [MediaProduct] id and never sees a stream URL, so none of ReChord's own audio
 * pipeline — EQ, AutoMix, bit-perfect USB output, downloads, cache, Cast — touches TIDAL
 * audio (see [TidalUnsupported]). The Player's engine runs on its own Media3 1.5 copy; see
 * tidal-player-shaded/build.gradle.kts for why.
 *
 * It sits beside ReChord's [PlaybackService] rather than inside it: starting a TIDAL track
 * pauses ReChord's player through its public MediaSession, and ReChord starting to play
 * pauses TIDAL. [TidalPlaybackService] exposes this path to the system (notification, lock
 * screen, headset) and is reached through a [MediaController], which lets Media3 decide
 * when the service goes foreground instead of a bare startForegroundService.
 *
 * Every call into the SDK is guarded: a failure becomes [TidalNowPlaying.error] on screen,
 * never a crash.
 */
object TidalPlayback {
    private const val TAG = "TidalPlayback"
    private val guard = CoroutineExceptionHandler { _, t -> fail(t) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + guard)
    private val _state = MutableStateFlow(TidalNowPlaying())
    val state: StateFlow<TidalNowPlaying> = _state.asStateFlow()

    private val init = Mutex()
    @Volatile private var player: Player? = null
    private var app: Application? = null
    private var eventsJob: Job? = null
    private var tickJob: Job? = null
    private var rechord: MediaController? = null
    private var session: MediaController? = null

    private fun fail(t: Throwable, message: String = "TIDAL couldn't play this track.") {
        Log.w(TAG, "TIDAL playback failed", t)
        _state.value = _state.value.copy(playing = false, buffering = false, error = message)
    }

    /** Builds the TIDAL Player once, off the main thread (it opens databases and threads). */
    private suspend fun ensurePlayer(context: Context): Player {
        player?.let { return it }
        return init.withLock {
            player ?: withContext(Dispatchers.IO) {
                val application = context.applicationContext as Application
                app = application
                val auth = TidalAccount.sdk(application)
                val events = EventProducer.getInstance(
                    auth.credentialsProvider,
                    EventsConfig(
                        maxDiskUsageBytes = 2_000_000,
                        blockedConsentCategories = emptySet(),
                        appVersion = "rechord-${BuildConfig.VERSION_NAME}",
                    ),
                    application,
                    CoroutineScope(SupervisorJob() + Dispatchers.IO),
                ).eventSender
                Player(
                    application = application,
                    credentialsProvider = auth.credentialsProvider,
                    eventSender = events,
                    version = BuildConfig.VERSION_NAME,
                )
            }.also { p ->
                player = p
                eventsJob = scope.launch { p.playbackEngine.events.collect { runCatching { onEvent(it) }.onFailure(::fail) } }
                tickJob = scope.launch {
                    while (isActive) {
                        val s = _state.value
                        if (s.playing) {
                            runCatching { p.playbackEngine.assetPosition }.getOrNull()?.let {
                                _state.value = s.copy(positionMs = (it * 1000).toLong())
                            }
                        }
                        delay(500)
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
                s.copy(index = i, positionMs = 0).also(::queueNext)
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
        else -> "TIDAL couldn't play this track."
    }

    /** Plays [tracks] from [startIndex] through the TIDAL Player. */
    fun play(context: Context, tracks: List<TidalTrack>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val index = startIndex.coerceIn(0, tracks.lastIndex)
        _state.value = TidalNowPlaying(queue = tracks, index = index, buffering = true)
        scope.launch {
            val p = try {
                ensurePlayer(context)
            } catch (t: Throwable) {
                fail(t, "TIDAL's player couldn't start on this device.")
                return@launch
            }
            MusicProviders.lastTidalTrackId = tracks[index].id
            pauseRechord(context)
            connectSession(context)
            guarded {
                p.playbackEngine.load(product(tracks[index]))
                p.playbackEngine.play()
            }
            queueNext(_state.value)
        }
    }

    private inline fun guarded(block: () -> Unit) {
        try { block() } catch (t: Throwable) { fail(t) }
    }

    private fun queueNext(s: TidalNowPlaying) {
        val next = s.queue.getOrNull(s.index + 1)
        guarded { player?.playbackEngine?.setNext(next?.let(::product)) }
    }

    private fun product(t: TidalTrack) = MediaProduct(ProductType.TRACK, t.id)

    fun togglePlay() {
        if (_state.value.playing) pause() else resume()
    }

    fun pause() = guarded { player?.playbackEngine?.pause() }

    fun resume() {
        val p = player ?: return
        app?.let(::pauseRechord)
        guarded { p.playbackEngine.play() }
    }

    fun next() {
        if (!_state.value.hasNext) return
        guarded { player?.playbackEngine?.skipToNext() }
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
        guarded {
            p.playbackEngine.load(product(s.queue[index]))
            p.playbackEngine.play()
        }
        queueNext(_state.value)
    }

    /** [ms] in milliseconds, which is what the engine's seek takes. */
    fun seekTo(ms: Long) = guarded { player?.playbackEngine?.seek(ms.toFloat()) }

    /** Stops TIDAL playback and releases the TIDAL Player (sign out, or the user closing it). */
    fun stop() {
        scope.launch {
            eventsJob?.cancel(); tickJob?.cancel()
            runCatching { player?.release() }
            player = null
            rechord?.release(); rechord = null
            session?.release(); session = null
            _state.value = TidalNowPlaying()
        }
    }

    /** Binds [TidalPlaybackService] so its MediaSession (and notification) exists while TIDAL plays. */
    private fun connectSession(context: Context) {
        if (session?.isConnected == true) return
        runCatching {
            val token = SessionToken(context, ComponentName(context, TidalPlaybackService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            future.addListener({ session = runCatching { future.get() }.getOrNull() }, MoreExecutors.directExecutor())
        }.onFailure { Log.w(TAG, "TIDAL media session unavailable", it) }
    }

    /**
     * Pauses ReChord's own player through its MediaSession, and keeps a controller on it so
     * ReChord starting to play pauses TIDAL in turn. Only one of the two plays at once.
     */
    private fun pauseRechord(context: Context) {
        rechord?.let { if (it.isConnected) { it.pause(); return } }
        runCatching {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            future.addListener({
                val c = runCatching { future.get() }.getOrNull() ?: return@addListener
                rechord = c
                c.pause()
                c.addListener(object : Media3Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying && _state.value.playing) pause()
                    }
                })
            }, MoreExecutors.directExecutor())
        }.onFailure { Log.w(TAG, "Couldn't reach ReChord's player", it) }
    }
}
