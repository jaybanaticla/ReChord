package com.music.bitchord.tidal

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicProviderTest {
    @Test fun parseFallsBackToYouTubeMusic() {
        assertEquals(MusicProvider.YOUTUBE_MUSIC, MusicProvider.parse(null, true))
        assertEquals(MusicProvider.YOUTUBE_MUSIC, MusicProvider.parse("SPOTIFY", true))
        assertEquals(MusicProvider.LOCAL, MusicProvider.parse("LOCAL", false))
    }

    @Test fun tidalNeedsAClientId() {
        assertEquals(MusicProvider.TIDAL, MusicProvider.parse("TIDAL", true))
        assertEquals(MusicProvider.YOUTUBE_MUSIC, MusicProvider.parse("TIDAL", false))
        assertEquals(listOf(MusicProvider.YOUTUBE_MUSIC, MusicProvider.LOCAL), MusicProvider.available(false))
        assertEquals(3, MusicProvider.available(true).size)
    }

    @Test fun shelvesKeepOrderAndDropEmptyOnes() {
        val p = { id: String, name: String -> TidalPlaylist(id, name) }
        val shelves = buildTidalShelves(
            daily = listOf(p("d1", "My Daily Discovery")),
            newRelease = listOf(p("n1", ""), p("n2", "x")),
            discovery = emptyList(),
            radio = listOf(p("r1", "Radio from your last song")),
            playlists = emptyList(),
        )
        assertEquals(listOf("Your Daily Mixes", "Mixes for you"), shelves.map { it.title })
        assertEquals(listOf("New Release Mix", "Radio from your last song"), shelves[1].items.map { it.name })
    }

    @Test fun failedMixesLeaveNothingBehind() {
        assertEquals(emptyList<TidalShelf>(), buildTidalShelves(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
    }
}
