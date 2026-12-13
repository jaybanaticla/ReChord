package com.music.bitchord.tidal

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Foreground service that keeps TIDAL playback alive in the background and publishes it
 * through its own MediaSession (notification, lock screen, headset). Separate from
 * ReChord's PlaybackService, whose session and pipeline TIDAL audio never enters.
 */
@UnstableApi
class TidalPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession.Builder(this, TidalSessionPlayer()).setId("tidal").build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        if (!TidalPlayback.state.value.playing) stopSelf()
    }

    override fun onDestroy() {
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
