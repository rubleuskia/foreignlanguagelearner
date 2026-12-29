package com.rubleuskia.foreignlanguagelearner.ui.account

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.profile.GuestTransfer
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorageException
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.network.account.AccountIdentity
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Whether the active profile's catalog has a download or import in flight (`CatalogModel.downloading` on iOS), or its
 * files are being sent to the synchronization: the account must not change under them.
 */
fun interface CatalogActivity {
    fun isBusy(): Boolean
}

/**
 * Device-level account state, the `AccountModel` of iOS: which profile is active, the sign-in in flight and the
 * one-time guest transfer. One instance for the process; the view models expose [state] and forward the actions.
 *
 * A profile switch closes the active Hilt profile scope, moves or deletes files while nothing holds them, records
 * the new profile (`account.active-profile.v1`) and opens its scope; [AccountUiState.profileGeneration] then tells
 * the UI to rebuild itself on the new profile's services. Every action that changes the account is refused with a
 * message while the catalog is busy ([CatalogActivity]).
 */
@Suppress("TooManyFunctions")
class AccountModel(
    private val gateway: AccountGateway,
    private val profiles: ProfileScopes,
    private val screens: ProfileScreens,
    private val transfer: GuestTransfer,
    private val storage: ProfileStorage,
    private val settings: DeviceSettings,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val catalog: CatalogActivity = CatalogActivity { false },
) {
    private val _state = MutableStateFlow(AccountUiState())
    val state: StateFlow<AccountUiState> = _state.asStateFlow()

    /** Serializes opening and switching profiles, so a restore cannot race a switch. */
    private val switching = Mutex()

    /** "Switch account": the hosted sign-out is open in the browser; the sign-in starts when the app resumes. */
    @Volatile
    /** The provider to sign in with once the hosted sign-out of "switch account" has brought the app back. */
    private var switchAccountPending: SignInProvider? = null

    /** The provider of the last sign-in attempt, for "Retry" after its failure. */
    private var attempted = SignInProvider.GOOGLE

    /** The profile is closed for a switch, which opens the next one itself. */
    @Volatile
    private var changingProfile = false

    val profile: AccountProfile get() = _state.value.profile

    /**
     * Opens the stored profile when none is open (process start, first activity): the saved account, else the
     * account of a kept cloud session, else the guest. Cheap when a profile is already open. An activity created in the
     * middle of a switch holds the main thread here and the switch needs that thread to finish, so it does not wait.
     */
    suspend fun restore() {
        if (changingProfile) return
        switching.withLock {
            if (profiles.activeProfile == null) {
                val stored = settings.activeProfile.first()
                val profile = stored ?: credentialsProfile() ?: AccountProfile.guest
                if (stored == null && !profile.isGuest) settings.setActiveProfile(profile)
                // No store of a removed account can be open before the first profile.
                withContext(io) { settings.profilesWithFilesToDelete().forEach { deleteFiles(it) } }
                profiles.open(profile)
                _state.update { it.copy(profile = profile) }
            }
        }
        scope.launch { refreshCloudSession() }
    }

    private suspend fun credentialsProfile(): AccountProfile? = cloudCredentials()?.profile

    private suspend fun cloudCredentials() = try {
        gateway.credentials()
    } catch (error: AccountSessionException) {
        Log.e(TAG, "Account session unreadable: ${error.error}")
        null
    }

    fun signIn(context: Context, provider: SignInProvider) {
        scope.launch { signInNow(context, provider) }
    }

    /**
     * Opens the hosted sign-in of [provider]; returns once the account is open, the transfer question is up or the
     * attempt ended.
     */
    suspend fun signInNow(context: Context, provider: SignInProvider) {
        if (_state.value.busy || refusedWhileCatalogBusy()) return
        attempted = provider
        _state.update { it.copy(busy = true, message = null, notice = null) }
        try {
            open(gateway.signIn(context, provider))
        } catch (@Suppress("SwallowedException") error: CancellationException) {
            // The learner closed the browser tab (`onResumed`): not an error, nothing changes. A cancellation of this
            // coroutine itself is rethrown by `ensureActive`.
            currentCoroutineContext().ensureActive()
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            Log.e(TAG, "Sign-in failed: $error")
            setMessage(error)
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    /** "Retry" under a failed sign-in of the guest: the same provider again. */
    fun retrySignIn(context: Context) = signIn(context, attempted)

    /**
     * "Switch Google account" (for an Apple account "Switch account"): ends the hosted-UI session in the browser first,
     * because a Custom Tab keeps the Cognito cookies (`DECISIONS.md`); the sign-in itself starts in [onResumed], when the
     * redirect brought the app back. Without a cloud session there is nothing to end and the sign-in starts at once.
     * The sign-in is with the provider of the open account: another provider is reached through "Sign out".
     */
    fun switchAccount(context: Context) {
        val provider = profile.signInProvider
        if (provider == null || _state.value.busy || refusedWhileCatalogBusy()) return
        if (!_state.value.cloudSession) {
            signIn(context, provider)
            return
        }
        _state.update { it.copy(message = null, notice = null) }
        switchAccountPending = provider
        try {
            gateway.signOutOfBrowser(context)
        } catch (error: AccountSessionException) {
            switchAccountPending = null
            setMessage(error)
        }
    }

    /**
     * The activity resumed. After the hosted sign-out of [switchAccount] the sign-in starts; otherwise a sign-in whose
     * browser tab was closed without a callback is cancelled, as the browser gives no signal itself.
     */
    fun onResumed(context: Context) {
        val provider = switchAccountPending
        if (provider != null) {
            switchAccountPending = null
            signIn(context, provider)
        } else {
            gateway.cancelSignIn()
        }
    }

    /**
     * Opens the profile of the synthetic test user, whose session `LiveTestSession` has already stored. The guest's data stays
     * with the guest, and cloud analysis is switched on: the test user is no person whose consent is needed.
     */
    suspend fun openLiveTest(identity: AccountIdentity) {
        val target = identity.profile
        if (target.id == profile.id) refreshCloudSession() else switchProfile(target, moveGuest = false)
        if (profile.id == target.id) settings.setCloudAnalysisEnabled(true)
    }

    /** Opens the account for a verified identity, first offering the one-time guest transfer when it applies. */
    private suspend fun open(identity: AccountIdentity) {
        val target = identity.profile
        val current = profile
        if (target.id == current.id) {
            settings.setActiveProfile(target)
            _state.update { it.copy(profile = target) }
            refreshCloudSession()
            return
        }
        val guestHasData = current.isGuest && profiles.hasLearningData()
        if (transfer.isOffered(current, target, guestHasLearningData = guestHasData)) {
            _state.update { it.copy(transferOffer = target) }
            return
        }
        switchProfile(target, moveGuest = false)
    }

    fun resolveTransfer(target: AccountProfile, move: Boolean) {
        scope.launch { resolveTransferNow(target, move) }
    }

    /**
     * Answers the transfer offer for [target]: `true` moves the guest's data into it, `false` keeps it with the guest.
     * The target is passed in because dismissing the dialog clears the offer before the action runs.
     */
    suspend fun resolveTransferNow(target: AccountProfile, move: Boolean) {
        if (_state.value.busy || target.isGuest || !profile.isGuest) return
        _state.update { it.copy(transferOffer = null, busy = true, message = null, notice = null) }
        try {
            switchProfile(target, moveGuest = move)
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    fun cancelTransfer() {
        _state.update { it.copy(transferOffer = null) }
    }

    fun cancelSignIn() {
        scope.launch { cancelSignInNow() }
    }

    /** Cancelling at the transfer question keeps the guest on screen, so the new account's cloud session ends. */
    suspend fun cancelSignInNow() {
        _state.update { it.copy(transferOffer = null) }
        if (profile.isGuest) endCloudSession()
    }

    fun signOut() {
        scope.launch { signOutNow() }
    }

    /** The session is cleared even when revocation fails, so the profile switches to the guest either way. */
    suspend fun signOutNow() {
        if (_state.value.busy || profile.isGuest || refusedWhileCatalogBusy()) return
        _state.update { it.copy(busy = true, message = null, notice = null) }
        try {
            endCloudSession()
            switchProfile(AccountProfile.guest, moveGuest = false)
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    fun deleteLocalData() {
        scope.launch { deleteLocalDataNow() }
    }

    /** Signs out and removes everything the account kept on this device; the cloud account itself stays. */
    suspend fun deleteLocalDataNow() {
        if (_state.value.busy || profile.isGuest || refusedWhileCatalogBusy()) return
        _state.update { it.copy(busy = true, message = null, notice = null) }
        try {
            val removal = Removal(profile.id, R.string.android_local_account_data_removed_at_next_launch)
            endCloudSession()
            switchProfile(AccountProfile.guest, moveGuest = false, removal = removal)
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    fun deleteAccount() {
        scope.launch { deleteAccountNow() }
    }

    /**
     * Deletes the account on the server, then everything it kept on this device, and opens the guest. Nothing changes on
     * this device until the server has confirmed.
     */
    suspend fun deleteAccountNow() {
        if (_state.value.busy || profile.isGuest || refusedWhileCatalogBusy()) return
        _state.update { it.copy(busy = true, message = null, notice = null) }
        try {
            val deleted = profile
            val removal = Removal(deleted.id, R.string.the_account_is_deleted_its_data_on_this_device_will_be)
            gateway.deleteAccount()
            // Before the screens close: an app that ends meanwhile opens the guest and deletes the files at its next launch.
            settings.removeActiveProfile(removal.profileId)
            switchProfile(AccountProfile.guest, moveGuest = false, removal = removal)
            // Cognito keeps no Apple token, so the backend cannot end the link at Apple: the person is told how (TN3194).
            val unlinked = deleted.provider != AccountProfile.Provider.APPLE || _state.value.message != null
            if (!unlinked && _state.value.notice == null) {
                _state.update { it.copy(notice = R.string.android_apple_account_deleted) }
            }
        } catch (error: AccountSessionException) {
            Log.e(TAG, "Account deletion failed: ${error.error}")
            setMessage(error)
        } catch (error: IOException) {
            // The deleted account stays open, without its cloud session.
            Log.e(TAG, "Removal of a deleted account is not recorded: $error")
            setMessage(error)
            refreshCloudSession()
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    private suspend fun endCloudSession() {
        try {
            gateway.signOut()
        } catch (error: AccountSessionException) {
            Log.e(TAG, "Sign-out failed: ${error.error}")
            setMessage(error)
        }
    }

    /**
     * Takes the screens away, releases the active profile, moves the guest's data when asked, records the new profile,
     * opens it and shows the screens again.
     * On a failure the previous profile stays active with the error shown; when only the files of [removal] could not be
     * deleted, the guest is active and the notice says so.
     */
    private suspend fun switchProfile(target: AccountProfile, moveGuest: Boolean, removal: Removal? = null) {
        changingProfile = true
        try {
            // The screens go first: one of them asking for its profile while none is open would end the app.
            screens.close()
            replaceProfile(target, moveGuest, removal)
        } finally {
            changingProfile = false
            screens.open()
        }
        refreshCloudSession()
    }

    private suspend fun replaceProfile(target: AccountProfile, moveGuest: Boolean, removal: Removal?) {
        switching.withLock {
            withContext(io) {
                // The previous store is released before its files are touched, as iOS drops the ProfileSession first.
                profiles.close()
                try {
                    if (moveGuest) transfer.transfer(target)
                    if (removal == null) {
                        settings.setActiveProfile(target)
                    } else {
                        settings.removeActiveProfile(removal.profileId)
                    }
                    _state.update { it.copy(profile = target) }
                    if (removal != null && !deleteFiles(removal.profileId)) {
                        _state.update { it.copy(notice = removal.postponed) }
                    }
                } catch (error: IOException) {
                    setMessage(error)
                } catch (error: ProfileStorageException) {
                    setMessage(error)
                }
                profiles.open(profile)
            }
        }
    }

    /** False when files of the removed profile stay on the device: the next launch tries again. */
    private suspend fun deleteFiles(profileId: String): Boolean = try {
        storage.deleteProfile(profileId)
        settings.markFilesDeleted(profileId)
        true
    } catch (error: IOException) {
        Log.e(TAG, "Files of a removed profile stay: $error")
        false
    }

    private suspend fun refreshCloudSession() {
        val current = profile
        val credentials = if (current.isGuest) null else cloudCredentials()
        _state.update {
            it.copy(cloudSession = current.isGuest || credentials != null, isOperator = credentials?.isOperator == true)
        }
    }

    private fun setMessage(error: Throwable) {
        _state.update { it.copy(message = error.localizableMessage) }
    }

    /** iOS: `guard CatalogModel.shared.downloading.isEmpty else { message = …; return }`. */
    private fun refusedWhileCatalogBusy(): Boolean {
        if (!catalog.isBusy()) return false
        _state.update { it.copy(message = LocalizableMessage(CATALOG_BUSY_MESSAGE)) }
        return true
    }

    /** The account that leaves this device, and what to say when its files could not be deleted at once. */
    private data class Removal(val profileId: String, @StringRes val postponed: Int)

    companion object {
        private const val TAG = "Login"

        /** The English key the screen localizes. */
        const val CATALOG_BUSY_MESSAGE = "Wait for the files to finish loading before changing the account."
    }
}
