package com.rubleuskia.foreignlanguagelearner.fixtures

import android.content.Context
import android.content.Intent
import android.util.Log
import com.rubleuskia.foreignlanguagelearner.BuildConfig
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.network.account.AccountIdentity
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject

/**
 * Signs the synthetic test user in with the session that `ForeignLanguageLearner.Release live-test android` left in the app's files,
 * so an agent can test model features without a person signing in (docs/LIVE_TESTING.md). Debug builds only.
 */
class LiveTestSession @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val session: AccountSession,
    private val account: AccountModel,
) {
    /** The file `live-test` writes; `expires_at` is epoch seconds. */
    @Serializable
    data class Tokens(
        @SerialName("access_token") val accessToken: String,
        @SerialName("refresh_token") val refreshToken: String,
        @SerialName("expires_at") val expiresAt: Long,
    )

    suspend fun open(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent?.getBooleanExtra(EXTRA, false) != true) return
        try {
            val tokens = take(File(context.filesDir, FILE_NAME)) ?: return
            session.adopt(identity, tokens.accessToken, tokens.refreshToken, tokens.expiresAt * MILLIS_PER_SECOND)
            account.openLiveTest(identity)
            Log.i(TAG, "Live test session opened")
        } catch (error: AccountSessionException) {
            Log.e(TAG, "Live test session failed: ${error.error}")
        } catch (@Suppress("SwallowedException") error: SerializationException) {
            // The parser's message quotes its input, which holds tokens.
            Log.e(TAG, "Live test session failed: unreadable file")
        }
    }

    companion object {
        const val EXTRA = "live-test-session"
        const val FILE_NAME = "live-test-session.json"
        val identity = AccountIdentity(SignInProvider.GOOGLE, subject = "live-test", email = null, name = "Live test")
        private const val TAG = "Login"
        private const val MILLIS_PER_SECOND = 1_000L

        /** Reads the session once: the file with the tokens does not stay on the device. */
        fun take(file: File): Tokens? {
            if (!file.exists()) return null
            val text = file.readText()
            file.delete()
            return Json.decodeFromString(Tokens.serializer(), text)
        }
    }
}
