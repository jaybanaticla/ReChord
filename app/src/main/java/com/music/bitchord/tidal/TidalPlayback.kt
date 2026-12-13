package com.music.bitchord.tidal

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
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
 * Audio is played only by the official, unmodified TIDAL Player (TIDAL Developer Terms
 * I.3): ReChord hands it a [MediaProduct] id and never sees a stream URL, so none of
 * ReChord's own audio pipeline — EQ, AutoMix, bit-perfect USB output, downloads, cache,
 * Cast — touches TIDAL audio (see [TidalUnsupported]).
 *
 * It sits beside ReChord's [PlaybackService] rather than inside it: starting a TIDAL
 * track pauses ReChord's player through its public MediaSession, and ReChord starting
 * to play pauses TIDAL. [TidalPlaybackService] exposes this path to the system through
 * its own MediaSession for notification, lock screen and headset controls.
 */
object TidalPlayback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(TidalNowPlaying())
    val state: StateFlow<TidalNowPlaying> = _state.asStateFlow()

    private var player: Player? = null
    private var app: Application? = null
    private var eventsJob: Job? = null
    private var tickJob: Job? = null
    private var rechord: MediaController? = null

    private fun ensurePlayer(context: Context): Player {
        player?.let { return it }
        val application = context.applicationContext as Application
        app = application
        val auth = TidalAccount.sdk(application)
        val events = EventProducer.getInstance(
            auth.credentialsProvider,
            EventsConfig(maxDiskUsageBytes = 2_000_000, blockedConsentCategories = emptySet(), appVersion = "rechord-${BuildConfig.VERSION_NAME}"),
            application,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ).eventSender
        val p = Player(
            application = application,
            credentialsProvider = auth.credentialsProvider,
            eventSender = events,
            version = BuildConfig.VERSION_NAME,
        )
        player = p
        eventsJob = scope.launch { p.playbackEngine.events.collect(::onEvent) }
        tickJob = scope.launch {
            while (isActive) {
                val s = _state.value
                if (s.playing) _state.value = s.copy(positionMs = (p.playbackEngine.assetPosition * 1000).toLong())
                delay(500)
            }
        }
        return p
    }

    private fun onEvent(e: Event) {
        val s = _state.value
        _state.value = when (e) {
            is Event.PlaybackStateChange -> s.copy(
                playing = e.playbackState == PlaybackState.PLAYING,
                buffering = e.playbackState == PlaybackState.STALLED,
                error = null,
            )
            is Event.MediaProductTransition -> {
                val id = e.mediaProduct.productId
                val i = s.queue.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: s.index
                queueNext(s.copy(index = i, positionMs = 0))
                s.copy(index = i, positionMs = 0)
            }
            is Event.MediaProductEnded -> if (!s.hasNext) s.copy(playing = false) else s
            is Event.Error -> s.copy(playing = false, buffering = false, error = errorText(e))
            else -> s
        }
    }

    private fun errorText(e: Event.Error): String = when (e) {
        is Event.Error.ContentNotAvailableForSubscription -> "This track needs a TIDAL subscription."
        is Event.Error.ContentNotAvailableInLocation -> "This track isn't available in your country."
        is Event.Error.NotAllowed -> "TIDAL didn't allow this track to play."
        is Event.Error.Network -> "Network problem — check your connection."
        else -> "TIDAL couldn't play this track."
    }

    /** Plays [tracks] from [startIndex] through the TIDAL Player. */
    fun play(context: Context, tracks: List<TidalTrack>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val p = ensurePlayer(context)
        val index = startIndex.coerceIn(0, tracks.lastIndex)
        pauseRechord(context)
        _state.value = TidalNowPlaying(queue = tracks, index = index, buffering = true)
        p.playbackEngine.load(product(tracks[index]))
        p.playbackEngine.play()
        queueNext(_state.value)
        ContextCompat.startForegroundService(context, Intent(context, TidalPlaybackService::class.java))
    }

    private fun queueNext(s: TidalNowPlaying) {
        val next = s.queue.getOrNull(s.index + 1)
        player?.playbackEngine?.setNext(next?.let(::product))
    }

    private fun product(t: TidalTrack) = MediaProduct(ProductType.TRACK, t.id)

    fun togglePlay() {
        val p = player ?: return
        if (_state.value.playing) p.playbackEngine.pause() else {
            app?.let(::pauseRechord)
            p.playbackEngine.play()
        }
    }

    fun pause() { player?.playbackEngine?.pause() }

    fun resume() {
        val p = player ?: return
        app?.let(::pauseRechord)
        p.playbackEngine.play()
    }

    fun next() {
        val s = _state.value
        if (!s.hasNext) return
        player?.playbackEngine?.skipToNext()
    }

    fun previous() {
        val s = _state.value
        val p = player ?: return
        if (s.positionMs > 3_000 || !s.hasPrevious) { p.playbackEngine.seek(0f); return }
        jumpTo(s.index - 1)
    }

    fun jumpTo(index: Int) {
        val s = _state.value
        val p = player ?: return
        if (index !in s.queue.indices) return
        _state.value = s.copy(index = index, positionMs = 0, buffering = true)
        p.playbackEngine.load(product(s.queue[index]))
        p.playbackEngine.play()
        queueNext(_state.value)
    }

    fun seekTo(ms: Long) { player?.playbackEngine?.seek(ms.toFloat()) }

    /** Stops TIDAL playback and releases the TIDAL Player (sign out, or the user closing it). */
    fun stop() {
        scope.launch {
            eventsJob?.cancel(); tickJob?.cancel()
            player?.release()
            player = null
            rechord?.release(); rechord = null
            _state.value = TidalNowPlaying()
        }
    }

    /**
     * Pauses ReChord's own player through its MediaSession, and keeps a controller on it
     * so ReChord starting to play pauses TIDAL in turn. Only one of the two plays at once.
     */
    private fun pauseRechord(context: Context) {
        rechord?.let { if (it.isConnected) { it.pause(); return } }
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
    }
}
