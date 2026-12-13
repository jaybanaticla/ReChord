package com.music.bitchord.tidal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TidalJsonTest {
    private val searchDoc = """
        {"data":[{"id":"111","type":"tracks"},{"id":"222","type":"tracks"},{"id":"9","type":"videos"}],
         "included":[
          {"id":"111","type":"tracks","attributes":{"title":"Song A","duration":"PT3M5S","explicit":true,"version":"Remastered"},
           "relationships":{"artists":{"data":[{"id":"7","type":"artists"}]},"albums":{"data":[{"id":"55","type":"albums"}]}}},
          {"id":"222","type":"tracks","attributes":{"title":"Song B","duration":"PT45S"}},
          {"id":"7","type":"artists","attributes":{"name":"Artist X"}},
          {"id":"55","type":"albums","attributes":{"title":"Album Y"},"relationships":{"coverArt":{"data":[{"id":"art1","type":"artworks"}]}}},
          {"id":"art1","type":"artworks","attributes":{"files":[
             {"href":"https://img/1280.jpg","meta":{"width":1280,"height":1280}},
             {"href":"https://img/640.jpg","meta":{"width":640,"height":640}},
             {"href":"https://img/320.jpg","meta":{"width":320,"height":320}}]}}],
         "links":{"self":"/x","next":"/searchResults/a/relationships/tracks?page%5Bcursor%5D=abc123&countryCode=US","meta":{"nextCursor":"abc123"}}}
    """.trimIndent()

    @Test fun mapsSearchTracksWithIncludedArtistsAlbumAndArtwork() {
        val page = TidalJson.tracks(searchDoc)
        assertEquals(2, page.items.size)
        val a = page.items[0]
        assertEquals("111", a.id)
        assertEquals("Song A (Remastered)", a.title)
        assertEquals(listOf("Artist X"), a.artists)
        assertEquals("Album Y", a.album)
        assertEquals(185, a.durationSec)
        assertTrue(a.explicit)
        assertEquals("https://img/640.jpg", a.artworkUrl)
        assertEquals("tidal:track:111", a.mediaId)
        assertEquals(45, page.items[1].durationSec)
        assertEquals("abc123", page.nextCursor)
    }

    @Test fun mapsPlaylistsAndAlbums() {
        val pl = TidalJson.playlists("""{"data":[{"id":"uuid-1","type":"playlists"}],"included":[{"id":"uuid-1","type":"playlists","attributes":{"name":"Road trip","numberOfItems":12}}]}""")
        assertEquals("Road trip", pl.items.single().name)
        assertEquals(12, pl.items.single().trackCount)
        assertNull(pl.nextCursor)
        val al = TidalJson.albums("""{"data":[{"id":"5","type":"albums","attributes":{"title":"LP","numberOfItems":10},"relationships":{"artists":{"data":[{"id":"1","type":"artists"}]}}}],"included":[{"id":"1","type":"artists","attributes":{"name":"Band"}}]}""")
        assertEquals("LP", al.items.single().title)
        assertEquals(listOf("Band"), al.items.single().artists)
    }

    @Test fun skipsRowsMissingRequiredFields() {
        val page = TidalJson.tracks("""{"data":[{"id":"1","type":"tracks"}],"included":[]}""")
        assertTrue(page.items.isEmpty())
    }

    @Test fun parsesIsoDurations() {
        assertEquals(185, TidalJson.isoDurationSeconds("PT3M5S"))
        assertEquals(3720, TidalJson.isoDurationSeconds("PT1H2M"))
        assertEquals(45, TidalJson.isoDurationSeconds("PT45.6S"))
        assertNull(TidalJson.isoDurationSeconds("P"))
        assertNull(TidalJson.isoDurationSeconds("3:05"))
        assertNull(TidalJson.isoDurationSeconds(null))
    }

    @Test fun cursorFromNextLink() {
        assertEquals("zz9", TidalJson.cursorFrom("/x?countryCode=US&page%5Bcursor%5D=zz9"))
        assertEquals("q1", TidalJson.cursorFrom("/x?page[cursor]=q1&a=b"))
        assertNull(TidalJson.cursorFrom("/x?countryCode=US"))
    }

    @Test fun requestPathsUseOfficialV2Endpoints() {
        assertEquals(
            "/searchResults/daft%20punk/relationships/tracks?countryCode=PH&include=tracks",
            TidalPaths.searchTracks(" daft punk ", "PH"),
        )
        assertEquals(
            "/userCollectionTracks/me/relationships/items?countryCode=US&include=items&page%5Bcursor%5D=c%2B1",
            TidalPaths.favoriteTracks("US", "c+1"),
        )
        assertEquals("/userCollectionPlaylists/me/relationships/items?countryCode=US&include=items", TidalPaths.myPlaylists("US"))
        assertEquals("/tracks?countryCode=US&filter%5Bid%5D=1,2&include=artists,albums", TidalPaths.tracksById(listOf("1", "2"), "US"))
        assertEquals("https://openapi.tidal.com/v2", TidalApi.BASE_URL)
    }
}
