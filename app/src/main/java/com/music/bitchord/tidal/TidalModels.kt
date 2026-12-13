package com.music.bitchord.tidal

/** A TIDAL catalogue track, as read from openapi.tidal.com/v2. Metadata only — never audio. */
data class TidalTrack(
    val id: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val durationSec: Int? = null,
    val explicit: Boolean = false,
    val artworkUrl: String? = null,
    /** The album's id, used to fetch cover art when the listing did not include it. */
    val albumId: String? = null,
) {
    val artistLine: String get() = artists.joinToString(", ")
    val mediaId: String get() = TidalUri.track(id)
}

data class TidalAlbum(
    val id: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val trackCount: Int? = null,
    val artworkUrl: String? = null,
)

data class TidalPlaylist(
    val id: String,
    val name: String,
    val trackCount: Int? = null,
    val artworkUrl: String? = null,
)

/** One page of a JSON:API collection plus the cursor for the next one, if any. */
data class TidalPage<T>(val items: List<T>, val nextCursor: String? = null)
