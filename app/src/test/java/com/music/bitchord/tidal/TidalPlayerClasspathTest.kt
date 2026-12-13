package com.music.bitchord.tidal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The v3 "TIDAL's player couldn't start" failure: excluding player-playback-engine (to swap
 * in the shaded copy) also dropped player-streaming-api, which only came in through it, so
 * the Player constructor threw NoClassDefFoundError. Resolving every type the Player and
 * its Dagger graph touch catches a missing artifact here instead of on a phone.
 */
class TidalPlayerClasspathTest {
    private fun resolveAll(name: String) {
        val c = Class.forName(name, false, javaClass.classLoader)
        c.declaredConstructors.forEach { it.parameterTypes }
        c.declaredMethods.forEach { it.returnType; it.parameterTypes }
        c.declaredFields.forEach { it.type }
        c.declaredClasses.forEach { resolveAll(it.name) }
    }

    @Test fun playerGraphResolves() {
        listOf(
            "com.tidal.sdk.player.Player",
            "com.tidal.sdk.player.streamingapi.StreamingApiTimeoutConfig",
            "com.tidal.sdk.player.di.DaggerPlayerComponent",
            "com.tidal.sdk.player.playbackengine.PlaybackEngine",
        ).forEach(::resolveAll)
    }
}

class TidalArtworkTest {
    private val albums = """
        {"data":[{"id":"1","type":"albums","attributes":{"title":"A"},
          "relationships":{"coverArt":{"data":[{"id":"art1","type":"artworks"}]}}},
         {"id":"2","type":"albums","attributes":{"title":"B"},
          "relationships":{"coverArt":{"data":[{"id":"vid","type":"artworks"}]}}}],
         "included":[
          {"id":"art1","type":"artworks","attributes":{"mediaType":"IMAGE","files":[
            {"href":"https://resources.tidal.com/images/x/1280x1280.jpg","meta":{"width":1280,"height":1280}},
            {"href":"https://resources.tidal.com/images/x/640x640.jpg","meta":{"width":640,"height":640}},
            {"href":"https://resources.tidal.com/images/x/160x160.jpg","meta":{"width":160,"height":160}}]}},
          {"id":"vid","type":"artworks","attributes":{"mediaType":"VIDEO","files":[
            {"href":"https://resources.tidal.com/videos/x/640.mp4","meta":{"width":640}}]}}]}
    """.trimIndent()

    @Test fun picksThe640ImageAndSkipsVideo() {
        val art = TidalJson.albumArt(albums)
        assertEquals(mapOf("1" to "https://resources.tidal.com/images/x/640x640.jpg"), art)
    }

    @Test fun trackKeepsItsAlbumIdWithoutTheAlbumIncluded() {
        val doc = """
            {"data":[{"id":"9","type":"tracks","attributes":{"title":"T","duration":"PT3M"},
              "relationships":{"albums":{"data":[{"id":"1","type":"albums"}]}}}]}
        """.trimIndent()
        val t = TidalJson.tracks(doc).items.single()
        assertEquals("1", t.albumId)
        assertNull(t.artworkUrl)
    }

    @Test fun albumsByIdAsksForCoverArt() {
        val p = TidalPaths.albumsById(listOf("1", "2"), "PH")
        assertTrue(p, p.startsWith("/albums?countryCode=PH&filter%5Bid%5D=1,2") && p.endsWith("&include=coverArt"))
    }
}
