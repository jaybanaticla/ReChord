package com.music.bitchord.tidal

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.music.bitchord.MainActivity

/** Receives rechord-tidal://auth/callback from TIDAL's login page and hands it to [TidalAccount]. */
class TidalAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.let { TidalAccount.finishBrowserLogin(applicationContext, it) }
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
