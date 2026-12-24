package com.rubleuskia.foreignlanguagelearner.data.di

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import dagger.hilt.EntryPoints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Owns the active [ProfileComponent]. Switching profiles ends the work of the previous profile's scope, closes its
 * database and builds a fresh component, so profile files can be moved in between (guest transfer).
 *
 * One profile is open per process, whichever manager opened it: a profile's database and DataStore refuse a
 * second instance on the same files, and the instrumented tests build a Hilt component, with its own manager,
 * for every test while the previous one is never closed. [open] therefore closes the profile of another
 * manager first.
 */
@Singleton
class ProfileScopeManager @Inject constructor(private val builder: Provider<ProfileComponentBuilder>) {
    private val state = MutableStateFlow<ActiveProfile?>(null)

    /** The active profile's component, or null while no profile is open (for example during a switch). */
    val active: StateFlow<ActiveProfile?> = state

    fun open(profile: AccountProfile): ActiveProfile {
        synchronized(ProfileScopeManager) {
            opener?.takeIf { it !== this }?.close()
            opener = this
        }
        close()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val component = builder.get().profile(profile).scope(scope).build()
        val entry = EntryPoints.get(component, ProfileEntryPoint::class.java)
        // Creating `default.db` now, off the main thread, is what makes the profile exist on disk (`isEmpty` false).
        scope.launch { entry.database().openHelper.writableDatabase }
        return ActiveProfile(profile, component, entry, scope).also { state.value = it }
    }

    /**
     * Ends the work in the profile's scope, then closes the database; blocks until both are done. A cancelled query
     * still runs to its end, and one that reaches a closed database throws past the cancellation and ends the process.
     */
    fun close() {
        val previous = state.value ?: return
        state.value = null
        runBlocking { previous.scope.coroutineContext.job.cancelAndJoin() }
        previous.entry.database().close()
    }

    class ActiveProfile(
        val profile: AccountProfile,
        val component: ProfileComponent,
        val entry: ProfileEntryPoint,
        /** Everything that uses the profile's database or files in the background runs here: [close] waits for it. */
        val scope: CoroutineScope,
    )

    companion object {
        /** The manager whose profile is open in this process. */
        private var opener: ProfileScopeManager? = null
    }
}
