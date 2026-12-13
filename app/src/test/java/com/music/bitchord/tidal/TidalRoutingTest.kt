package com.music.bitchord.tidal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TidalRoutingTest {
    @Test fun tidalIdsRoundTrip() {
        assertEquals("tidal:track:12345", TidalUri.track("12345"))
        assertEquals("12345", TidalUri.trackId("tidal:track:12345"))
        assertNull(TidalUri.trackId("tidal:track:"))
        assertNull(TidalUri.trackId("tidal:track:12/../x"))
        assertNull(TidalUri.trackId("dQw4w9WgXcQ"))
    }

    @Test fun tidalItemsGoToTheTidalPlayerAndNeverToTheStreamResolver() {
        assertEquals(PlaybackRoute.TIDAL_PLAYER, TidalRouting.routeFor("tidal:track:1"))
        assertEquals(PlaybackRoute.RECHORD, TidalRouting.routeFor("dQw4w9WgXcQ"))
        assertEquals(PlaybackRoute.RECHORD, TidalRouting.routeFor("bitchord://source/addon-1/abc"))
        assertEquals(PlaybackRoute.RECHORD, TidalRouting.routeFor(null))
    }

    @Test fun rechordAudioFeaturesAreOffForTidalTracksOnly() {
        TidalUnsupported.entries.forEach { feature ->
            assertFalse(TidalUnsupported.appliesTo("tidal:track:1", feature))
            assertTrue(TidalUnsupported.appliesTo("dQw4w9WgXcQ", feature))
        }
        assertTrue(TidalUnsupported.entries.map { it.name }.containsAll(listOf("EQUALIZER", "AUTOMIX", "BIT_PERFECT", "DOWNLOADS", "CAST")))
    }
}
