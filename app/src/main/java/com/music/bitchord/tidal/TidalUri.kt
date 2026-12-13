package com.music.bitchord.tidal

/**
 * Media ids for TIDAL items, and the routing rule that keeps them away from ReChord's
 * stream resolver.
 *
 * A TIDAL track is never turned into a stream URL inside ReChord: TIDAL's developer
 * terms require playback through the official, unmodified TIDAL Player. So anything
 * carrying a `tidal:` id is routed to [TidalPlayback] and the regular
 * [SourceResolver][com.music.bitchord.data.sources.SourceResolver] is never asked for it.
 */
object TidalUri {
    const val SCHEME = "tidal"
    private const val TRACK_PREFIX = "tidal:track:"

    fun track(id: String): String = TRACK_PREFIX + id

    /** The TIDAL track id in [mediaId], or null when it is not a TIDAL track id. */
    fun trackId(mediaId: String?): String? {
        if (mediaId == null || !mediaId.startsWith(TRACK_PREFIX)) return null
        val id = mediaId.removePrefix(TRACK_PREFIX)
        return id.takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
    }

    fun isTidal(mediaId: String?): Boolean = mediaId?.startsWith("$SCHEME:") == true
}

/** Which playback path an item takes. */
enum class PlaybackRoute { RECHORD, TIDAL_PLAYER }

object TidalRouting {
    fun routeFor(mediaId: String?): PlaybackRoute =
        if (TidalUri.isTidal(mediaId)) PlaybackRoute.TIDAL_PLAYER else PlaybackRoute.RECHORD
}

/**
 * ReChord features that do not apply to TIDAL tracks, because the audio never leaves the
 * official TIDAL Player. The TIDAL screen hides these rather than working around them.
 */
enum class TidalUnsupported(val label: String) {
    EQUALIZER("Equalizer and audio effects"),
    AUTOMIX("AutoMix and crossfade"),
    BIT_PERFECT("Bit-perfect USB DAC output"),
    DOWNLOADS("Downloads and offline audio cache"),
    CAST("Google Cast"),
    LISTEN_TOGETHER("Listen Together"),
    ;

    companion object {
        fun appliesTo(mediaId: String?, feature: TidalUnsupported): Boolean =
            !TidalUri.isTidal(mediaId)
    }
}
