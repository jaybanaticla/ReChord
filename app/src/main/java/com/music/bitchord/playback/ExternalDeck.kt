package com.music.bitchord.playback

import androidx.media3.common.Player

/**
 * A player owned by another engine (the official TIDAL Player) that ReChord's media session
 * can stand in front of, so its tracks use the app's one player UI, queue and notification.
 */
interface ExternalDeck : Player {
    /** ReChord took the session back (the user started something else): stop sounding. */
    fun onSessionLeft()
}

/**
 * Process-wide handle on the running [PlaybackService]'s session, so an external engine
 * can put its deck in front of it. Main thread only.
 */
object ExternalDeckHost {
    internal var showHook: ((ExternalDeck) -> Unit)? = null
    internal var leaveHook: (() -> Unit)? = null

    /** False when the playback service is not running yet. */
    fun show(deck: ExternalDeck): Boolean {
        val s = showHook ?: return false
        s(deck)
        return true
    }

    fun leave() { leaveHook?.invoke() }
}
