package com.music.bitchord.tidal

import org.junit.Assert.assertEquals
import org.junit.Test

/** v5 on the emulator: /searchResults/{query}/… now answers 400 "Invalid resource ID". */
class TidalSearchTest {
    @Test fun searchUsesTheQueryFilter() {
        assertEquals(
            "/searchResults?countryCode=PH&filter%5Bquery%5D=get%20lucky&include=tracks",
            TidalPaths.search(" get lucky ", "tracks", "PH"),
        )
    }

    @Test fun readsHitsFromTheSearchResultsRelationship() {
        val doc = """
            {"data":{"id":"opaque-1","type":"searchResults",
              "relationships":{"tracks":{"data":[{"id":"9","type":"tracks"}],
                "links":{"meta":{"nextCursor":"abc"}}}}},
             "included":[{"id":"9","type":"tracks","attributes":{"title":"Get Lucky","duration":"PT4M8S"},
               "relationships":{"albums":{"data":[{"id":"1","type":"albums"}]}}}]}
        """.trimIndent()
        val (id, reshaped) = TidalJson.searchRelationship(doc, "tracks")
        assertEquals("opaque-1", id)
        val page = TidalJson.tracks(reshaped)
        assertEquals(listOf("Get Lucky"), page.items.map { it.title })
        assertEquals("abc", page.nextCursor)
        assertEquals("1", page.items.single().albumId)
    }
}
