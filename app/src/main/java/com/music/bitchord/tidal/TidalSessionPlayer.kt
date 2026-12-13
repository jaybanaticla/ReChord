package com.music.bitchord.tidal

import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.music.bitchord.playback.ExternalDeck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * TIDAL playback as a Media3 [Player], put in front of ReChord's own media session (see
 * [ExternalDeck]) while a TIDAL track plays. The app's mini player, full player, queue,
 * notification, lock screen and headset buttons therefore drive TIDAL exactly as they drive
 * a YouTube track. It only forwards commands; the audio is produced by the official TIDAL
 * Player in [TidalPlayback].
 */
@UnstableApi
class TidalSessionPlayer : SimpleBasePlayer(Looper.getMainLooper()), ExternalDeck {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        scope.launch { TidalPlayback.state.collect { invalidateState() } }
    }

    override fun onSessionLeft() = TidalPlayback.pause()

    override fun getState(): State {
        val s = TidalPlayback.state.value
        val builder = State.Builder().setAvailableCommands(COMMANDS)
        if (s.queue.isEmpty() || s.index < 0) {
            return builder.setPlaybackState(Player.STATE_IDLE).build()
        }
        val items = s.queue.mapIndexed { i, t ->
            itemData(i, t, if (i == s.index) label(s) else null)
        }
        val error = s.error?.let { PlaybackException(it, null, ERROR_CODE) }
        return builder
            .setPlaylist(items)
            .setCurrentMediaItemIndex(s.index)
            .setContentPositionMs(
                if (s.playing) PositionSupplier.getExtrapolating(s.positionMs, 1f)
                else PositionSupplier.getConstant(s.positionMs),
            )
            .setPlayWhenReady(
                error == null && (s.playing || s.buffering),
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            )
            .setPlaybackState(
                when {
                    error != null -> Player.STATE_IDLE
                    s.buffering -> Player.STATE_BUFFERING
                    else -> Player.STATE_READY
                },
            )
            .setPlayerError(error)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) TidalPlayback.resume() else TidalPlayback.pause()
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> = done()

    override fun handleStop(): ListenableFuture<*> {
        TidalPlayback.pause()
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val s = TidalPlayback.state.value
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> TidalPlayback.next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> TidalPlayback.previous()
            else -> if (mediaItemIndex != s.index && mediaItemIndex >= 0) TidalPlayback.jumpTo(mediaItemIndex)
                else TidalPlayback.seekTo(positionMs.coerceAtLeast(0))
        }
        return done()
    }

    /** Only TIDAL rows can join a TIDAL queue; anything else is left out. */
    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        TidalPlayback.insert(index, mediaItems.mapNotNull(::trackOf))
        return done()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        TidalPlayback.move(fromIndex, toIndex, newIndex)
        return done()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        TidalPlayback.remove(fromIndex, toIndex)
        return done()
    }

    // The facade hands a whole new queue back to ReChord before it reaches here.
    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> = done()

    override fun handleRelease(): ListenableFuture<*> = done()

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    companion object {
        /** PlaybackException code whose message is shown as-is by the player UI. */
        const val ERROR_CODE = PlaybackException.CUSTOM_ERROR_CODE_BASE + 7_001

        private val COMMANDS = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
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
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
            )
            .build()

        /** The keys PlayerConnection's MediaItem.toSong() reads. */
        private const val EXTRA_DURATION = "bitchord.durationText"
        private const val EXTRA_EXPLICIT = "bitchord.explicit"
        private const val EXTRA_PLAYBACK_SOURCE = "bitchord.playbackSource"
        private const val EXTRA_SOURCE_QUALITY = "bitchord.sourceQuality"

        fun mediaItemOf(t: TidalTrack, label: String? = null): MediaItem {
            val extras = Bundle().apply {
                label?.let { putString(EXTRA_SOURCE_QUALITY, it) }
                t.durationSec?.let { putString(EXTRA_DURATION, "%d:%02d".format(it / 60, it % 60)) }
                if (t.explicit) putBoolean(EXTRA_EXPLICIT, true)
                putString(EXTRA_PLAYBACK_SOURCE, "TIDAL")
                putString(EXTRA_TIDAL_ALBUM_ID, t.albumId)
            }
            return MediaItem.Builder()
                .setMediaId(t.mediaId)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(t.title)
                        .setArtist(t.artistLine.ifBlank { "TIDAL" })
                        .setAlbumTitle(t.album)
                        .setArtworkUri(t.artworkUrl?.let(Uri::parse))
                        .setStation("TIDAL")
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .setExtras(extras)
                        .build(),
                )
                .build()
        }

        private const val EXTRA_TIDAL_ALBUM_ID = "tidal.albumId"

        /** A TIDAL row back from a MediaItem (queue adds from the app's own menus). */
        fun trackOf(item: MediaItem): TidalTrack? {
            val id = TidalUri.trackId(item.mediaId) ?: return null
            val m = item.mediaMetadata
            return TidalTrack(
                id = id,
                title = m.title?.toString().orEmpty(),
                artists = listOfNotNull(m.artist?.toString()?.takeIf { it.isNotBlank() }),
                album = m.albumTitle?.toString(),
                artworkUrl = m.artworkUri?.toString(),
                albumId = m.extras?.getString(EXTRA_TIDAL_ALBUM_ID),
            )
        }

        /** What the full player's small TIDAL label adds: the stream, and "30s preview". */
        private fun label(s: TidalNowPlaying): String? =
            listOfNotNull(s.streamInfo, if (s.preview) "30s preview" else null).joinToString(" · ").ifBlank { null }

        private fun itemData(i: Int, t: TidalTrack, label: String?): MediaItemData =
            // The uid must be unique per row: the same track can sit in a queue twice.
            MediaItemData.Builder("$i:${t.mediaId}")
                .setMediaItem(mediaItemOf(t, label))
                .setDurationUs((t.durationSec ?: 0).toLong() * 1_000_000L)
                .build()
    }
}
