package com.music.bitchord.tidal

import com.music.bitchord.BuildConfig

/**
 * Build-time TIDAL configuration.
 *
 * The client id is injected from the TIDAL_CLIENT_ID Gradle property, local.properties
 * entry or environment variable (see docs/tidal.md) and is never committed. Without it
 * the TIDAL source stays hidden behind a "not configured" row.
 *
 * No client secret is used: phone sign-in is Authorization Code + PKCE and TV sign-in
 * is Device Login, neither of which needs one in a public client.
 */
object TidalConfig {
    /** Registered in the TIDAL developer dashboard as the app's redirect URI. */
    const val REDIRECT_URI = "rechord-tidal://auth/callback"

    /** Scopes requested at sign-in. Must also be enabled for the app in the dashboard. */
    val SCOPES: Set<String> = setOf("user.read", "collection.read", "playlists.read", "search.read", "playback", "recommendations.read")

    /** Storage key for the SDK's encrypted credential store. */
    const val CREDENTIALS_KEY = "rechord.tidal"

    val clientId: String get() = BuildConfig.TIDAL_CLIENT_ID

    val isConfigured: Boolean get() = isConfigured(clientId)

    fun isConfigured(id: String?): Boolean = !id.isNullOrBlank() && id.trim().length >= 8
}
