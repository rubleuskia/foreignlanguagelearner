package com.rubleuskia.foreignlanguagelearner.network.account

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.secrets.SessionSecrets
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * The Google or Apple account the learner signed in with. The subject is the provider's stable user ID, so a profile keeps
 * its local data across sign-ins.
 */
data class AccountIdentity(val provider: SignInProvider, val subject: String, val email: String?, val name: String?) {
    val profile: AccountProfile get() = AccountProfile.account(provider, subject, email, name)
}

/**
 * The cloud session of the signed-in account. `isOperator` only picks which library routes the app calls; the
 * backend checks the `operator` group on every request. `expiresAt` is epoch milliseconds.
 */
@Serializable
data class AccountCredentials(
    val clientID: String,
    val apiURL: String,
    /** Whose [subject] it is; the profile of the account is found by both. */
    val provider: SignInProvider,
    val subject: String,
    val email: String?,
    val name: String?,
    val isOperator: Boolean,
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
) {
    /** The profile of the account this session belongs to. */
    val profile: AccountProfile get() = AccountProfile.account(provider, subject, email, name)
}

interface AccountCredentialStore {
    @Throws(AccountSessionException::class)
    fun load(): AccountCredentials?

    @Throws(AccountSessionException::class)
    fun save(value: AccountCredentials?)
}

/** The Keychain item `account-session-v1` of iOS, kept in the Keystore-backed `SessionSecrets` of the data module. */
class SecretsAccountCredentialStore(private val secrets: SessionSecrets) : AccountCredentialStore {
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): AccountCredentials? {
        val stored = storage { secrets.read(KEY) } ?: return null
        return try {
            json.decodeFromString(AccountCredentials.serializer(), stored)
        } catch (error: SerializationException) {
            throw AccountSessionException(AccountSessionError.STORAGE, error)
        } catch (error: IllegalArgumentException) {
            throw AccountSessionException(AccountSessionError.STORAGE, error)
        }
    }

    override fun save(value: AccountCredentials?) {
        storage { secrets.write(KEY, value?.let { json.encodeToString(AccountCredentials.serializer(), it) }) }
    }

    /** Keystore, cipher and Base64 failures are one storage error, as the Keychain statuses are on iOS. */
    private inline fun <T> storage(block: () -> T): T = try {
        block()
    } catch (error: GeneralSecurityException) {
        throw AccountSessionException(AccountSessionError.STORAGE, error)
    } catch (error: IOException) {
        throw AccountSessionException(AccountSessionError.STORAGE, error)
    } catch (error: IllegalArgumentException) {
        throw AccountSessionException(AccountSessionError.STORAGE, error)
    } catch (error: IllegalStateException) {
        throw AccountSessionException(AccountSessionError.STORAGE, error)
    }

    private companion object {
        const val KEY = "account-session-v1"
    }
}

/** An in-memory store for tests and previews. */
class MemoryAccountCredentialStore(initial: AccountCredentials? = null) : AccountCredentialStore {
    @Volatile
    var value: AccountCredentials? = initial
        private set

    override fun load(): AccountCredentials? = value

    override fun save(value: AccountCredentials?) {
        this.value = value
    }
}

/** The session failures of `AccountSessionError`; the messages are the English keys the UI localizes. */
enum class AccountSessionError(val userMessage: String) {
    SIGN_IN_REQUIRED("Sign in to your account in Settings."),
    DENIED("This account has no access to this feature."),
    UNAVAILABLE("Sign-in is temporarily unavailable. Please try again."),
    STORAGE("Could not access the account session in the device's secure storage."),
    CHANGED("The account changed. Refresh and try again."),
    NOT_DELETED("The account was not deleted. Please try again."),
}

class AccountSessionException(val error: AccountSessionError, cause: Throwable? = null) :
    Exception(error.userMessage, cause),
    LocalizableFailure {
    override val text = LocalizableMessage(error.userMessage)
}
