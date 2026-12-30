package com.rubleuskia.foreignlanguagelearner.network.account

import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.network.BuildConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The Cognito app client, hosted login and API the account session talks to. The defaults are the iOS values
 * (`AccountSession.swift`, `BuiltinLibraryService.swift`); `BuildConfig` overrides come from the Gradle properties
 * `fll.accountClientId`, `fll.accountLoginUrl` and `fll.accountApiUrl` and are validated like the Info.plist keys.
 */
data class AccountConfig(
    val clientID: String,
    val loginUrl: HttpUrl,
    val apiUrl: HttpUrl,
    val callbackUrl: String = CALLBACK_URL,
) {
    /** The hosted sign-in that goes straight to the provider's own page: Google's account chooser or Apple's sign-in. */
    fun login(provider: SignInProvider): CognitoLogin =
        CognitoLogin(loginUrl, clientID, callbackUrl, identityProvider = provider.cognitoName, scope = SCOPE)

    companion object {
        const val DEFAULT_CLIENT_ID = "6lsol40jf4jq189v89ar5o73cu"
        const val DEFAULT_LOGIN_URL = "https://fll-operator-558378327643.auth.eu-north-1.amazoncognito.com"
        const val DEFAULT_API_URL = "https://5h6q49tdi4.execute-api.eu-north-1.amazonaws.com"

        /** Registered on the pool's app client. */
        const val CALLBACK_URL = "fll://operator/callback"
        const val SCOPE = "openid email profile aws.cognito.signin.user.admin"
        const val OPERATOR_GROUP = "operator"

        val default: AccountConfig by lazy {
            AccountConfig(
                clientID = BuildConfig.ACCOUNT_CLIENT_ID.ifBlank { DEFAULT_CLIENT_ID },
                loginUrl = validated(BuildConfig.ACCOUNT_LOGIN_URL) ?: DEFAULT_LOGIN_URL.toHttpUrl(),
                apiUrl = validated(BuildConfig.ACCOUNT_API_URL) ?: DEFAULT_API_URL.toHttpUrl(),
            )
        }

        /** `https`, a host, no credentials, no query, no fragment: anything else falls back to the built-in value. */
        fun validated(value: String): HttpUrl? {
            val url = value.toHttpUrlOrNull() ?: return null
            val plain = url.scheme == "https" && url.host.isNotEmpty() && url.username.isEmpty() && url.password.isEmpty()
            return url.takeIf { plain && it.query == null && it.fragment == null }
        }
    }
}
