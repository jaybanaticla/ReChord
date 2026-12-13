package com.music.bitchord.tidal

/** What the TIDAL screen shows, derived from configuration and the SDK's credentials. */
sealed interface TidalAuthState {
    /** No TIDAL_CLIENT_ID in this build. */
    data object NotConfigured : TidalAuthState
    data object SignedOut : TidalAuthState
    data object Working : TidalAuthState
    /** TV Device Login: the user enters [userCode] at [verificationUri]. */
    data class AwaitingDevice(val userCode: String, val verificationUri: String, val completeUri: String?) : TidalAuthState
    data class SignedIn(val userId: String?) : TidalAuthState
    data class Failed(val message: String) : TidalAuthState

    companion object {
        /** Pure resolution used at startup and after every credentials change. */
        fun resolve(configured: Boolean, loggedIn: Boolean, userId: String? = null): TidalAuthState = when {
            !configured -> NotConfigured
            loggedIn -> SignedIn(userId)
            else -> SignedOut
        }

        /** A redirect is only ours when it matches the registered URI and carries a code or an error. */
        fun isOurRedirect(uri: String?): Boolean {
            if (uri.isNullOrBlank()) return false
            if (!uri.startsWith(TidalConfig.REDIRECT_URI)) return false
            val query = uri.substringAfter('?', "")
            return query.split('&').any { it.startsWith("code=") || it.startsWith("error=") }
        }
    }
}
