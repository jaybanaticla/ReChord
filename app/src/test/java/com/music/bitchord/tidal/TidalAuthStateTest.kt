package com.music.bitchord.tidal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TidalAuthStateTest {
    @Test fun unconfiguredBuildIsAlwaysNotConfigured() {
        assertEquals(TidalAuthState.NotConfigured, TidalAuthState.resolve(configured = false, loggedIn = true, userId = "1"))
        assertFalse(TidalConfig.isConfigured(""))
        assertFalse(TidalConfig.isConfigured("   "))
        assertFalse(TidalConfig.isConfigured(null))
        assertTrue(TidalConfig.isConfigured("abcdEFGH1234"))
    }

    @Test fun resolvesSignedInAndOut() {
        assertEquals(TidalAuthState.SignedIn("42"), TidalAuthState.resolve(true, true, "42"))
        assertEquals(TidalAuthState.SignedOut, TidalAuthState.resolve(true, false))
    }

    @Test fun acceptsOnlyOurRedirectWithCodeOrError() {
        assertTrue(TidalAuthState.isOurRedirect("rechord-tidal://auth/callback?code=abc&state=x"))
        assertTrue(TidalAuthState.isOurRedirect("rechord-tidal://auth/callback?error=access_denied"))
        assertFalse(TidalAuthState.isOurRedirect("rechord-tidal://auth/callback"))
        assertFalse(TidalAuthState.isOurRedirect("https://evil.example/callback?code=abc"))
        assertFalse(TidalAuthState.isOurRedirect(null))
    }

    @Test fun requestsNoMoreThanReadAndPlaybackScopes() {
        assertEquals(
            setOf("user.read", "collection.read", "playlists.read", "search.read", "playback", "recommendations.read"),
            TidalConfig.SCOPES,
        )
        assertTrue(TidalConfig.SCOPES.none { it.endsWith(".write") })
    }
}
