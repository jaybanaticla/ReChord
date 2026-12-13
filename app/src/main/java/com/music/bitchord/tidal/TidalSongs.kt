package com.music.bitchord.tidal

import com.music.bitchord.data.model.Song

/** TIDAL rows as ReChord [Song]s, so they render in the same lists as YouTube and addon results. */
object TidalSongs {
    fun toSong(t: TidalTrack): Song = Song(
        videoId = t.mediaId,
        title = t.title,
        artist = t.artistLine.ifBlank { "TIDAL" },
        thumbnailUrl = t.artworkUrl,
        durationText = t.durationSec?.let { "%d:%02d".format(it / 60, it % 60) },
        albumName = t.album,
    )
}
