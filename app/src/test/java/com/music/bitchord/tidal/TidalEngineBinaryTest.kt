package com.music.bitchord.tidal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The crash on TIDAL play: TIDAL's engine was compiled against Media3 1.5 and ran against
 * ReChord's 1.11 (AbstractMethodError in its DRM callback, NoSuchMethodError for
 * LoadControl.Parameters). These pin that the engine on the classpath is the relocated
 * copy paired with its own Media3 1.5, and never ReChord's androidx.media3.
 */
class TidalEngineBinaryTest {
    private val relocated = "com.music.bitchord.tidal.media3v15"

    @Test fun drmCallbackImplementsTheRelocatedMedia3Interface() {
        val cb = Class.forName("com.tidal.sdk.player.playbackengine.drm.TidalMediaDrmCallback")
        val names = cb.interfaces.map { it.name }
        assertTrue(names.toString(), names.contains("$relocated.exoplayer.drm.MediaDrmCallback"))
        assertTrue(names.none { it.startsWith("androidx.media3.") })
        // 1.5's signature: executeKeyRequest returns byte[], exactly what TIDAL implements.
        val iface = Class.forName("$relocated.exoplayer.drm.MediaDrmCallback")
        val m = iface.methods.single { it.name == "executeKeyRequest" }
        assertEquals(ByteArray::class.java, m.returnType)
    }

    @Test fun extendedExoPlayerIsBuiltOnTheRelocatedExoPlayer() {
        val p = Class.forName("com.tidal.sdk.player.playbackengine.player.ExtendedExoPlayer")
        assertTrue(p.interfaces.any { it.name == "$relocated.exoplayer.ExoPlayer" })
    }

    @Test fun loadControlParametersConstructorTheEngineCallsExists() {
        val params = Class.forName("$relocated.exoplayer.LoadControl\$Parameters")
        assertTrue(params.constructors.any { it.parameterCount == 9 })
    }

    @Test fun relocatedMedia3IsVersion1_5() {
        val info = Class.forName("$relocated.common.MediaLibraryInfo")
        assertEquals("1.5.0", info.getField("VERSION").get(null))
    }
}
