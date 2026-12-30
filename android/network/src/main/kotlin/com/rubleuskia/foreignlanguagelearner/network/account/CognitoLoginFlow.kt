package com.rubleuskia.foreignlanguagelearner.network.account

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs the hosted sign-in in a Custom Tab and returns the authorization code with its PKCE verifier (the
 * `CognitoLoginFlow` of iOS, whose `ASWebAuthenticationSession` is replaced by Chrome plus [CognitoCallbackActivity]).
 * The tab is not ephemeral: Google's account chooser remembers the browser's accounts, and "switch account" opens
 * [CognitoLogin.logoutUrl] first (`DECISIONS.md`).
 *
 * The browser gives no signal when the user closes the tab without signing in; the screen that started the sign-in
 * calls [cancel] when it resumes without a result (the Activity's `onResume` after the tab closed).
 */
@Singleton
class CognitoLoginFlow @Inject constructor(private val config: AccountConfig) {
    /** What `AccountSession.signIn` needs. */
    data class Authorization(val code: String, val verifier: String)

    private val mutex = Mutex()
    private var pending: CompletableDeferred<String>? = null

    val isSigningIn: Boolean get() = pending != null

    /**
     * Opens the hosted login and suspends until the callback arrives. Throws `ContextAnalysisException(BUSY)` while
     * another sign-in is open, `AccountSessionException(UNAVAILABLE)` without a browser, [CognitoLoginException] for a
     * refused or malformed callback and `CancellationException` after [cancel].
     */
    suspend fun signIn(context: Context, provider: SignInProvider, pkce: CognitoPKCE = CognitoPKCE()): Authorization {
        val login = config.login(provider)
        val deferred = CompletableDeferred<String>()
        mutex.withLock {
            if (pending != null) throw ContextAnalysisException(ContextAnalysisError.BUSY)
            pending = deferred
        }
        try {
            open(context, pkce.loginUrl(login).toString())
            val callback = deferred.await()
            return Authorization(pkce.code(callback, login), pkce.verifier)
        } finally {
            mutex.withLock { if (pending === deferred) pending = null }
        }
    }

    /** Ends the Cognito hosted-UI session in the browser ("switch account"); the redirect lands on the callback and is ignored. */
    fun signOutOfBrowser(context: Context) = open(context, config.login(SignInProvider.GOOGLE).logoutUrl.toString())

    /** The user came back without a callback: the waiting [signIn] ends with `CancellationException`. */
    fun cancel() {
        pending?.cancel()
    }

    /** Called by [CognitoCallbackActivity]; false when no sign-in is waiting (for example after the logout redirect). */
    fun handleCallback(uri: String): Boolean = pending?.complete(uri) == true

    private fun open(context: Context, url: String) {
        try {
            CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
        } catch (error: ActivityNotFoundException) {
            throw AccountSessionException(AccountSessionError.UNAVAILABLE, error)
        }
    }
}
