package com.rubleuskia.foreignlanguagelearner.premium

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSession
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import kotlinx.coroutines.CancellationException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Qualifier

/** The account backend as the free places and Premium need it. */
interface PremiumBackend {
    /** The open account with a live cloud session (`hasCatalogAccess` on iOS); null for a guest and an ended session. */
    suspend fun account(): String?

    /** Null for operators, who have no limits. */
    suspend fun allowance(): LibraryAllowance?

    /** Reports a purchase and returns the allowance it gives. */
    suspend fun activate(purchaseToken: String): LibraryAllowance

    /** Takes a free place for an own book; repeating the same id costs nothing. */
    suspend fun claimPersonalBook(id: UUID)

    /**
     * Takes a free place for a catalog book that is already in the library, so that it stays open without Premium.
     * Nothing is downloaded: the request is the one that adds a book from the catalog.
     */
    suspend fun claimCatalogBook(id: String)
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

    override suspend fun claimPersonalBook(id: UUID) = client.claimPersonalBook(id)

    override suspend fun claimCatalogBook(id: String) {
        client.importCatalogBook(id)
    }
}

/**
 * Asks the account backend before an own book enters the library, and before own audio and text are sent to be
 * synchronized. Replacing the files of an existing book, YouTube videos, the built-in free book and restoring a backup
 * are not new books and do not come here.
 */
class PersonalBookGate @Inject constructor(private val backend: PremiumBackend) {
    /**
     * The reason to stop before the learner picks files; null also when the backend cannot be reached, because [claim]
     * decides anyway.
     */
    suspend fun obstacle(): LibraryLimit? = obstacle { allowance ->
        LibraryLimit.PERSONAL_BOOKS.takeIf { !allowance.premium && allowance.personalBooks.remaining == 0 }
    }

    /**
     * The reason to stop before the learner picks files to synchronize, which only Premium gives and which takes no free
     * place. Null also for an operator and when the backend cannot be reached: the server refuses the request anyway.
     */
    suspend fun alignmentObstacle(): LibraryLimit? = obstacle { allowance ->
        LibraryLimit.PREMIUM_REQUIRED.takeIf { !allowance.premium }
    }

    private suspend fun obstacle(limit: (LibraryAllowance) -> LibraryLimit?): LibraryLimit? {
        if (backend.account() == null) return LibraryLimit.SIGN_IN_REQUIRED
        val allowance = try {
            backend.allowance()
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
            null
        }
        return allowance?.let(limit)
    }

    suspend fun signedIn(): Boolean = backend.account() != null

    suspend fun claim(id: UUID) {
        if (backend.account() == null) throw LibraryLimitException(LibraryLimit.SIGN_IN_REQUIRED)
        backend.claimPersonalBook(id)
    }
}
