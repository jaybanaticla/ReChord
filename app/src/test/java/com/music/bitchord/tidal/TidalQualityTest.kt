package com.music.bitchord.tidal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TidalQualityTest {
    @Test fun defaultsToLossless() {
        assertEquals(TidalQuality.LOSSLESS, TidalQuality.parse(null))
        assertEquals(TidalQuality.LOSSLESS, TidalQuality.parse("LOW"))
        assertEquals(TidalQuality.HI_RES_LOSSLESS, TidalQuality.parse("HI_RES_LOSSLESS"))
    }

    @Test fun everyChoiceIsAPlayerAudioQuality() {
        TidalQuality.entries.forEach { com.tidal.sdk.player.common.model.AudioQuality.valueOf(it.name) }
    }

    @Test fun describesTheStream() {
        assertEquals("FLAC 24-bit/96 kHz", streamInfo("HI_RES_LOSSLESS", "flac", 24, 96000, 2_000_000))
        assertEquals("FLAC 16-bit/44.1 kHz", streamInfo("LOSSLESS", "FLAC", 16, 44100, null))
        assertEquals("AAC 320 kbps", streamInfo("HIGH", "mp4a.40.2", null, 44100, 320_000))
        assertEquals("Low", streamInfo("LOW", null, null, null, null))
        assertNull(streamInfo(null, null, null, null, null))
    }
}
