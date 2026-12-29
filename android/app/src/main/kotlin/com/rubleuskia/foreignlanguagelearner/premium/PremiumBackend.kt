package com.rubleuskia.foreignlanguagelearner.premium

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Qualifier

/** The account backend as Premium needs it. */
interface PremiumBackend {
    /** The open account with a live cloud session (`hasCatalogAccess` on iOS); null for a guest and an ended session. */
    suspend fun account(): String?

    /** Null for operators, who have no limits. */
    suspend fun allowance(): LibraryAllowance?

    /** Reports a purchase and returns the allowance it gives. */
    suspend fun activate(purchaseToken: String): LibraryAllowance

    /** What the account has used of the synchronization hours and of its cloud storage. */
    suspend fun usage(): CloudAlignmentUsage
}

/** The backend of the build type, before its answers about Premium are kept for the open profile. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class Unrecorded

class AccountPremiumBackend @Inject constructor(
    private val profiles: ProfileScopeManager,
    private val session: AccountSession,
    private val client: CloudAlignmentClient,
) : PremiumBackend {
    /**
     * During a sign-in the session is already the new account's while the profile of the previous one is still open:
     * that is no open account, or the answers about one account would be kept in the profile of another.
     */
    override suspend fun account(): String? {
        val profile = profiles.active.value?.profile?.takeIf { !it.isGuest } ?: return null
        val credentials = try {
            session.credentialsSnapshot()
        } catch (@Suppress("SwallowedException") error: AccountSessionException) {
            null
        } ?: return null
        val signedIn = AccountProfile.google(credentials.subject, credentials.email, credentials.name)
        return profile.id.takeIf { it == signedIn.id }
    }

    override suspend fun allowance(): LibraryAllowance? = client.libraryAllowance()

    override suspend fun activate(purchaseToken: String): LibraryAllowance = client.activatePurchase(purchaseToken)

    override suspend fun usage(): CloudAlignmentUsage = client.usage()
}

/**
 * Own files are part of Premium: a new book, the files of a book in the library, and audio and text to be synchronized.
 * The result of a synchronization the service prepared, YouTube videos, the free books and restoring a backup do not
 * come here (`PersonalBookGate` on iOS).
 */
class PersonalBookGate @Inject constructor(private val backend: PremiumBackend, private val known: KnownPremium) {
    /** What the own files are for, which the Premium page names. */
    enum class Purpose(val limit: LibraryLimit) {
        BOOK(LibraryLimit.PERSONAL_BOOKS),
        SYNCHRONIZATION(LibraryLimit.PREMIUM_REQUIRED),
    }

    /**
     * The reason to show the Premium page instead of the import, from what the device knows without asking anybody. Null
     * also when it knows nothing: the import opens and asks [obstacle] itself.
     */
    suspend fun knownObstacle(purpose: Purpose): LibraryLimit? =
        purpose.limit.takeIf { backend.account() == null || known.states().first() == false }

    /**
     * The reason to stop before the learner picks files. Null also for an operator and when the backend cannot be
     * reached: [claim] and the server decide anyway.
     */
    suspend fun obstacle(purpose: Purpose): LibraryLimit? {
        if (backend.account() == null) return purpose.limit
        val allowance = try {
            backend.allowance()
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
            null
        }
        return purpose.limit.takeIf { allowance != null && !allowance.premium }
    }

    suspend fun signedIn(): Boolean = backend.account() != null

    /** The last check before own files enter the library. Without a connection the last known Premium is enough. */
    suspend fun claim() {
        if (backend.account() == null) throw LibraryLimitException(LibraryLimit.PERSONAL_BOOKS)
        val allowance = try {
            backend.allowance()
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            if (known.states().first() == true) return
            throw error
        }
        if (allowance != null && !allowance.premium) throw LibraryLimitException(LibraryLimit.PERSONAL_BOOKS)
    }
}
