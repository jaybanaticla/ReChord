package com.music.bitchord.tidal

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.tidal.sdk.auth.TidalAuth
import com.tidal.sdk.auth.model.AuthConfig
import com.tidal.sdk.auth.model.AuthResult
import com.tidal.sdk.auth.model.LoginConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The user's own TIDAL sign-in, through the official TIDAL Auth SDK only.
 *
 * Phone/tablet: Authorization Code + PKCE in the browser, back through
 * [TidalConfig.REDIRECT_URI]. TV: Device Login (link.tidal.com + code). Tokens live in
 * the SDK's own encrypted credential store and are never read or kept by ReChord;
 * [token] asks the SDK every time, which is what lets it refresh them.
 */
object TidalAccount {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<TidalAuthState>(
        if (TidalConfig.isConfigured) TidalAuthState.SignedOut else TidalAuthState.NotConfigured,
    )
    val state: StateFlow<TidalAuthState> = _state.asStateFlow()

    @Volatile private var auth: TidalAuth? = null
    private var deviceJob: Job? = null

    val api: TidalApi by lazy { TidalApi(token = { token() }) }

    fun init(context: Context) {
        if (!TidalConfig.isConfigured) return
        scope.launch {
            val a = runCatching { sdk(context) }.getOrNull() ?: return@launch
            refreshState(a)
        }
    }

    internal fun sdk(context: Context): TidalAuth = auth ?: synchronized(this) {
        auth ?: TidalAuth.getInstance(
            AuthConfig(
                clientId = TidalConfig.clientId,
                credentialsKey = TidalConfig.CREDENTIALS_KEY,
                scopes = TidalConfig.SCOPES,
            ),
            context.applicationContext,
        ).also { auth = it }
    }

    private suspend fun refreshState(a: TidalAuth) {
        val loggedIn = a.credentialsProvider.isUserLoggedIn()
        val userId = if (loggedIn) a.credentialsProvider.getCredentials().successData?.userId else null
        _state.value = TidalAuthState.resolve(TidalConfig.isConfigured, loggedIn, userId)
    }

    /** A fresh user token from the SDK, or null when signed out. */
    suspend fun token(): String? {
        val a = auth ?: return null
        if (!a.credentialsProvider.isUserLoggedIn()) return null
        return a.credentialsProvider.getCredentials().successData?.token
    }

    /** Phone sign-in: opens TIDAL's login page in the browser. */
    fun startBrowserLogin(context: Context) {
        if (!TidalConfig.isConfigured) return
        val uri = sdk(context).auth.initializeLogin(TidalConfig.REDIRECT_URI, LoginConfig())
        _state.value = TidalAuthState.Working
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            _state.value = TidalAuthState.Failed("No browser available to sign in to TIDAL")
        }
    }

    /** Called by [TidalAuthRedirectActivity] with the redirect TIDAL sent back. */
    fun finishBrowserLogin(context: Context, redirect: Uri) {
        val query = redirect.query
        if (!TidalAuthState.isOurRedirect(redirect.toString()) || query == null) {
            _state.value = TidalAuthState.SignedOut
            return
        }
        scope.launch {
            val a = sdk(context)
            when (val r = a.auth.finalizeLogin(query)) {
                is AuthResult.Success -> refreshState(a)
                is AuthResult.Failure -> _state.value = TidalAuthState.Failed(r.message?.toString() ?: "TIDAL sign-in failed")
            }
        }
    }

    /**
     * TV sign-in. TIDAL documents Device Login as limited to approved clients for now; if
     * TIDAL refuses it for this client the screen says so instead of hanging.
     */
    fun startDeviceLogin(context: Context) {
        if (!TidalConfig.isConfigured) return
        deviceJob?.cancel()
        _state.value = TidalAuthState.Working
        deviceJob = scope.launch {
            val a = sdk(context)
            val init = a.auth.initializeDeviceLogin()
            val data = init.successData
            if (data == null) {
                _state.value = TidalAuthState.Failed("TIDAL TV sign-in isn't available for this app yet. Sign in on a phone instead.")
                return@launch
            }
            _state.value = TidalAuthState.AwaitingDevice(data.userCode, data.verificationUri, data.verificationUriComplete)
            when (a.auth.finalizeDeviceLogin(data.deviceCode)) {
                is AuthResult.Success -> refreshState(a)
                is AuthResult.Failure -> _state.value = TidalAuthState.Failed("The TV code expired. Try again.")
            }
        }
    }

    fun cancel() {
        deviceJob?.cancel()
        _state.value = TidalAuthState.resolve(TidalConfig.isConfigured, auth?.credentialsProvider?.isUserLoggedIn() == true)
    }

    /** Signs out, clearing the SDK's stored tokens, and stops any TIDAL playback. */
    fun signOut(context: Context) {
        deviceJob?.cancel()
        TidalPlayback.stop()
        scope.launch {
            runCatching { sdk(context).auth.logout() }
            _state.value = TidalAuthState.resolve(TidalConfig.isConfigured, loggedIn = false)
        }
    }
}
