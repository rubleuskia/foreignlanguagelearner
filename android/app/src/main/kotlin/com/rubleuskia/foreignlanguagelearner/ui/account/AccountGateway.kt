package com.rubleuskia.foreignlanguagelearner.ui.account

import android.content.Context
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountIdentity
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.CognitoLoginFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The cloud side of the account as the [AccountModel] sees it: the hosted sign-in in the browser and the Cognito
 * session on this device. Tests replace it with a fake; the app binds [CognitoAccountGateway].
 */
interface AccountGateway {
    /** Opens the hosted sign-in of [provider] from [context] (an activity) and exchanges the code; the verified identity. */
    suspend fun signIn(context: Context, provider: SignInProvider): AccountIdentity

    /** Ends the cloud session: clears the stored tokens, then revokes the refresh token. */
    suspend fun signOut()

    /** Deletes the account on the server, then the stored session; after a failure both stay. */
    suspend fun deleteAccount()

    /** The stored session, or null when none is kept on this device (never signed in, signed out, refresh refused). */
    suspend fun credentials(): AccountCredentials?

    /** Ends the Cognito hosted-UI session in the browser ("switch account"); the redirect returns to the app. */
    fun signOutOfBrowser(context: Context)

    /** The app resumed without a callback: a waiting [signIn] ends with `CancellationException`. */
    fun cancelSignIn()
}

/** [CognitoLoginFlow] for the browser part and [AccountSession] for the tokens. */
@Singleton
class CognitoAccountGateway @Inject constructor(
    private val flow: CognitoLoginFlow,
    private val session: AccountSession,
) : AccountGateway {
    override suspend fun signIn(context: Context, provider: SignInProvider): AccountIdentity {
        val authorization = flow.signIn(context, provider)
        return session.signIn(authorization.code, authorization.verifier)
    }

    override suspend fun signOut() = session.signOut()

    override suspend fun deleteAccount() = session.deleteAccount()

    override suspend fun credentials(): AccountCredentials? = session.credentialsSnapshot()

    override fun signOutOfBrowser(context: Context) = flow.signOutOfBrowser(context)

    override fun cancelSignIn() = flow.cancel()
}
