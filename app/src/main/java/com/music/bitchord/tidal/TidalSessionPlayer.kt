package com.music.bitchord.tidal

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import android.net.Uri
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * A Media3 [Player] facade over [TidalPlayback], so the system media controls, lock
 * screen, Bluetooth buttons and Android Auto/Wear see TIDAL playback. It only forwards
 * commands; the audio itself is produced by the TIDAL Player.
 */
@UnstableApi
class TidalSessionPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        scope.launch { TidalPlayback.state.collect { invalidateState() } }
    }

    override fun getState(): State {
        val s = TidalPlayback.state.value
        val commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            )
            .build()
        val builder = State.Builder().setAvailableCommands(commands)
        if (s.queue.isEmpty() || s.index < 0) {
            return builder.setPlaybackState(Player.STATE_IDLE).build()
        }
        // The uid must be unique per row: the same track can sit in a queue twice, and
        // SimpleBasePlayer rejects a playlist with duplicate uids.
        val items = s.queue.mapIndexed { i, t ->
            MediaItemData.Builder("$i:${t.mediaId}")
                .setMediaItem(
                    MediaItem.Builder()
                        .setMediaId(t.mediaId)
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(t.title)
                                .setArtist(t.artistLine)
                                .setAlbumTitle(t.album)
                                .setArtworkUri(t.artworkUrl?.let(Uri::parse))
                                .setStation("TIDAL")
                                .build(),
                        )
                        .build(),
                )
                .setDurationUs((t.durationSec ?: 0).toLong() * 1_000_000L)
                .build()
        }
        return builder
            .setPlaylist(items)
            .setCurrentMediaItemIndex(s.index)
            .setContentPositionMs(s.positionMs)
            .setPlayWhenReady(s.playing || s.buffering, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (s.buffering) Player.STATE_BUFFERING else Player.STATE_READY)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) TidalPlayback.resume() else TidalPlayback.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        TidalPlayback.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val s = TidalPlayback.state.value
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> TidalPlayback.next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> TidalPlayback.previous()
            else -> if (mediaItemIndex != s.index && mediaItemIndex >= 0) TidalPlayback.jumpTo(mediaItemIndex)
                else TidalPlayback.seekTo(positionMs.coerceAtLeast(0))
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        scope.cancel()
        return Futures.immediateVoidFuture()
    }
}
