package com.rubleuskia.foreignlanguagelearner.ui.account

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.library.LibraryStartup
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The per-profile object tree as the [AccountModel] drives it: open one profile, close it before its files move.
 * The app binds [HiltProfileScopes] over the Hilt `ProfileComponent`; tests use a fake that records the switches.
 */
interface ProfileScopes {
    /** The open profile, or null between a close and the next open. */
    val activeProfile: AccountProfile?

    fun open(profile: AccountProfile)

    fun close()

    /** Guest data worth offering to move: anything the learner created or read (`ProfileSession.hasLearningData`). */
    suspend fun hasLearningData(): Boolean
}

@Singleton
class HiltProfileScopes @Inject constructor(
    private val manager: ProfileScopeManager,
    private val startup: LibraryStartup,
) : ProfileScopes {
    override val activeProfile: AccountProfile? get() = manager.active.value?.profile

    override fun open(profile: AccountProfile) {
        manager.open(profile)
        startup.start()
    }

    /** The startup job stops first: it reads the vocabulary index and the database that are about to close. */
    override fun close() {
        startup.stop()
        manager.close()
    }

    override suspend fun hasLearningData(): Boolean {
        val database = manager.active.value?.entry?.database() ?: return false
        return database.learningItems().all().isNotEmpty() ||
            database.dictionaryEntries().all().isNotEmpty() ||
            database.readingVocabulary().wordCount() > 0 ||
            database.userActivityEvents().all().isNotEmpty()
    }
}
