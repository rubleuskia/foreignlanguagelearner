package com.rubleuskia.foreignlanguagelearner.ui.account

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.profile.GuestTransfer
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorageException
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountIdentity
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The profile rules of `AccountModel` on iOS with a fake cloud and fake profile scopes: a sign-in switches to the
 * account's profile, a failure or a closed browser keeps the guest, a sign-out returns to the guest, the guest's data
 * moves once when the learner asks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountModelTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()

    /** Everything, the DataStore included, runs on the test scheduler, so `advanceUntilIdle` completes a switch. */
    private val storeScope = CoroutineScope(SupervisorJob() + dispatcher)

    /** The model's own scope on the test scheduler: `backgroundScope` tasks are not run by `advanceUntilIdle`. */
    private val modelScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val context: Context = ContextWrapper(null)
    private lateinit var storage: ProfileStorage
    private lateinit var settings: DeviceSettings
    private lateinit var gateway: FakeGateway
    private lateinit var profiles: FakeProfileScopes
    private val screens = FakeProfileScreens()
    private var catalogBusy = false

    private val identity = AccountIdentity(
        SignInProvider.GOOGLE,
        subject = "107",
        email = "a@example.com",
        name = "Anna B",
    )
    private val account = AccountProfile.google(subject = "107", email = "a@example.com", name = "Anna B")

    @Before
    fun setUp() {
        val files = temporary.newFolder("files")
        storage = ProfileStorage(ProfileStorage.Roots(files = files, caches = temporary.newFolder("cache")))
        val store = PreferenceDataStoreFactory.create(scope = storeScope) { File(files, DeviceSettings.FILE_NAME) }
        settings = DeviceSettings(store)
        gateway = FakeGateway()
        profiles = FakeProfileScopes(storage, screens)
    }

    @After
    fun tearDown() {
        // A test that failed half-way must not leave a folder the temporary folder cannot delete.
        storage.file(ProfileStorage.Item.LIBRARY, account.id).setWritable(true)
        modelScope.cancel()
        storeScope.cancel()
    }

    private fun model(): AccountModel = AccountModel(
        gateway,
        profiles,
        screens,
        GuestTransfer(storage, settings),
        storage,
        settings,
        scope = modelScope,
        io = dispatcher,
        catalog = { catalogBusy },
    )

    private fun credentials(isOperator: Boolean = false) = AccountCredentials(
        clientID = "client",
        apiURL = "https://api.example.com/",
        provider = identity.provider,
        subject = identity.subject,
        email = identity.email,
        name = identity.name,
        isOperator = isOperator,
        accessToken = "access",
        refreshToken = "refresh",
        expiresAt = Long.MAX_VALUE,
    )

    @Test
    fun liveTestOpensItsOwnProfileWithCloudAnalysisOn() = runTest(dispatcher) {
        val model = model()
        model.restore()
        advanceUntilIdle()
        model.openLiveTest(identity)
        advanceUntilIdle()
        assertEquals(account, model.profile)
        assertNull(model.state.value.transferOffer)
        assertTrue(settings.isCloudAnalysisEnabled.first())
        model.signOutNow()
        advanceUntilIdle()
        assertFalse(settings.isCloudAnalysisEnabled.first())
    }

    @Test
    fun launchOpensTheGuestWhenNothingIsStored() = runTest(dispatcher) {
        val model = model()
        model.restore()
        advanceUntilIdle()
        assertEquals(AccountProfile.guest, model.profile)
        assertEquals(listOf(AccountProfile.guest), profiles.opened)
        assertEquals(AccountStatus.SignedOut, model.state.value.status)
        assertTrue(model.state.value.cloudSession)
    }

    @Test
    fun launchRestoresTheStoredAccountAndItsCloudSession() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials(isOperator = true)
        val model = model()
        model.restore()
        advanceUntilIdle()
        assertEquals(account, model.profile)
        assertEquals(listOf(account), profiles.opened)
        assertEquals(AccountStatus.SignedIn(account, cloudSession = true, isOperator = true), model.state.value.status)
        model.restore()
        assertEquals("a second restore does not reopen", listOf(account), profiles.opened)
    }

    @Test
    fun launchAdoptsAKeptCloudSessionWithoutAStoredProfile() = runTest(dispatcher) {
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        assertEquals(account, model.profile)
        assertEquals(account, settings.activeProfile.first())
    }

    @Test
    fun storedAccountWithoutCloudSessionStaysOnScreenAsSignedIn() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        val model = model()
        model.restore()
        advanceUntilIdle()
        assertEquals(
            AccountStatus.SignedIn(account, cloudSession = false, isOperator = false),
            model.state.value.status,
        )
    }

    @Test
    fun signInSwitchesTheGuestToTheAccountProfile() = runTest(dispatcher) {
        val model = model()
        model.restore()
        gateway.identity = identity
        gateway.stored = credentials()

        model.signInNow(context, SignInProvider.GOOGLE)
        advanceUntilIdle()

        assertEquals(account, model.profile)
        assertEquals(listOf(AccountProfile.guest, account), profiles.opened)
        assertEquals(1, profiles.closed)
        assertEquals(account, settings.activeProfile.first())
        assertTrue("the screens are back", screens.shown)
        assertEquals(AccountStatus.SignedIn(account, cloudSession = true, isOperator = false), model.state.value.status)
        assertNull(model.state.value.transferOffer)
        assertFalse("an empty guest is not offered", settings.isGuestTransferred())
    }

    @Test
    fun signInFailureKeepsTheGuestAndShowsTheMessage() = runTest(dispatcher) {
        val model = model()
        model.restore()
        gateway.failure = AccountSessionException(AccountSessionError.DENIED)

        model.signInNow(context, SignInProvider.GOOGLE)
        advanceUntilIdle()

        assertEquals(AccountProfile.guest, model.profile)
        assertEquals(listOf(AccountProfile.guest), profiles.opened)
        assertEquals(0, profiles.closed)
        assertEquals(
            AccountStatus.Error(LocalizableMessage(AccountSessionError.DENIED.userMessage), AccountProfile.guest),
            model.state.value.status,
        )
        assertNull(settings.activeProfile.first())
    }

    @Test
    fun resumingWithoutACallbackCancelsTheSignInQuietly() = runTest(dispatcher) {
        val model = model()
        model.restore()
        gateway.hold = CompletableDeferred()
        val attempt = launch { model.signInNow(context, SignInProvider.GOOGLE) }
        advanceUntilIdle()
        assertEquals(AccountStatus.SigningIn, model.state.value.status)
        assertTrue(gateway.signInStarted)

        model.onResumed(context)
        advanceUntilIdle()

        assertTrue(attempt.isCompleted)
        assertEquals(AccountStatus.SignedOut, model.state.value.status)
        assertEquals(AccountProfile.guest, model.profile)
        assertNull(model.state.value.message)
        assertEquals(listOf(AccountProfile.guest), profiles.opened)
    }

    @Test
    fun switchAccountEndsTheBrowserSessionAndSignsInOnResume() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        val other = AccountIdentity(SignInProvider.GOOGLE, subject = "108", email = "b@example.com", name = null)
        gateway.identity = other

        model.switchAccount(context)
        assertEquals(1, gateway.browserSignOuts)
        assertFalse(gateway.signInStarted)
        model.onResumed(context)
        advanceUntilIdle()

        assertEquals(AccountProfile.google("108", "b@example.com", null), model.profile)
        assertEquals(listOf(account, model.profile), profiles.opened)
    }

    // Sign in with Apple: the account an iPhone user made with Apple is reached on Android too.

    private val appleIdentity = AccountIdentity(SignInProvider.APPLE, subject = "001.apple", email = null, name = null)
    private val appleAccount = AccountProfile.account(SignInProvider.APPLE, "001.apple", email = null, name = null)

    @Test
    fun signInWithAppleOpensTheProfileOfTheAppleAccount() = runTest(dispatcher) {
        val model = model()
        model.restore()
        gateway.identity = appleIdentity
        gateway.stored = credentials().copy(provider = SignInProvider.APPLE, subject = "001.apple", email = null, name = null)

        model.signInNow(context, SignInProvider.APPLE)
        advanceUntilIdle()

        assertEquals(listOf(SignInProvider.APPLE), gateway.asked)
        assertEquals(appleAccount, model.profile)
        assertTrue(model.profile.id.startsWith("apple-"))
        assertEquals(appleAccount, settings.activeProfile.first())
        assertTrue(model.state.value.cloudSession)
        assertEquals("Apple", model.profile.displayName)
    }

    /** The same person's Google account is another account: nothing joins them by e-mail. */
    @Test
    fun theSameSubjectAtGoogleAndAtAppleAreTwoAccounts() = runTest(dispatcher) {
        val google = AccountIdentity(SignInProvider.GOOGLE, subject = "1", email = "a@example.com", name = null)
        val apple = google.copy(provider = SignInProvider.APPLE)
        assertFalse(google.profile.id == apple.profile.id)
        assertEquals(AccountProfile.Provider.APPLE, apple.profile.provider)
    }

    @Test
    fun aKeptAppleSessionOpensItsProfileAtLaunch() = runTest(dispatcher) {
        gateway.stored = credentials().copy(provider = SignInProvider.APPLE, subject = "001.apple", email = null, name = null)
        val model = model()
        model.restore()
        advanceUntilIdle()
        assertEquals(appleAccount, model.profile)
        assertEquals(listOf(appleAccount), profiles.opened)
    }

    @Test
    fun switchingAnAppleAccountSignsInWithAppleAgain() = runTest(dispatcher) {
        settings.setActiveProfile(appleAccount)
        gateway.stored = credentials().copy(provider = SignInProvider.APPLE, subject = "001.apple", email = null, name = null)
        val model = model()
        model.restore()
        advanceUntilIdle()
        gateway.identity = appleIdentity.copy(subject = "002.apple")

        model.switchAccount(context)
        assertEquals(1, gateway.browserSignOuts)
        model.onResumed(context)
        advanceUntilIdle()

        assertEquals(listOf(SignInProvider.APPLE), gateway.asked)
        assertEquals(AccountProfile.account(SignInProvider.APPLE, "002.apple", null, null), model.profile)
    }

    @Test
    fun retryAfterAFailedSignInAsksTheSameProvider() = runTest(dispatcher) {
        val model = model()
        model.restore()
        gateway.failure = AccountSessionException(AccountSessionError.UNAVAILABLE)
        model.signInNow(context, SignInProvider.APPLE)
        advanceUntilIdle()
        assertEquals(AccountProfile.guest, model.profile)

        gateway.failure = null
        gateway.identity = appleIdentity
        model.retrySignIn(context)
        advanceUntilIdle()
        assertEquals(listOf(SignInProvider.APPLE, SignInProvider.APPLE), gateway.asked)
        assertEquals(appleAccount, model.profile)
    }

    /** The backend cannot end the link at Apple, so the person is told how to do it (Apple's TN3194). */
    @Test
    fun deletingAnAppleAccountSaysHowToStopUsingAppleWithTheApp() = runTest(dispatcher) {
        settings.setActiveProfile(appleAccount)
        gateway.stored = credentials().copy(provider = SignInProvider.APPLE, subject = "001.apple", email = null, name = null)
        val model = model()
        model.restore()
        advanceUntilIdle()

        model.deleteAccountNow()
        advanceUntilIdle()

        assertEquals(AccountProfile.guest, model.profile)
        assertNull(model.state.value.message)
        assertEquals(R.string.android_apple_account_deleted, model.state.value.notice)
    }

    @Test
    fun signOutReturnsToTheGuestEvenWhenRevocationFails() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        gateway.signOutFailure = AccountSessionException(AccountSessionError.UNAVAILABLE)

        model.signOutNow()
        advanceUntilIdle()

        assertEquals(AccountProfile.guest, model.profile)
        assertEquals(listOf(account, AccountProfile.guest), profiles.opened)
        assertNull(settings.activeProfile.first())
        assertTrue(gateway.signedOut)
        assertEquals(
            AccountStatus.Error(LocalizableMessage(AccountSessionError.UNAVAILABLE.userMessage), AccountProfile.guest),
            model.state.value.status,
        )
        assertTrue("the account keeps its data on the device", storage.filesRoot(account.id).exists())
    }

    @Test
    fun guestDataIsOfferedOnceAndMovesWhenAccepted() = runTest(dispatcher) {
        val model = model()
        model.restore()
        profiles.learningData = true
        gateway.identity = identity
        gateway.stored = credentials()

        model.signInNow(context, SignInProvider.GOOGLE)
        advanceUntilIdle()
        assertEquals("the question is asked before any switch", AccountProfile.guest, model.profile)
        assertEquals(account, model.state.value.transferOffer)
        assertEquals(AccountStatus.SignedOut, model.state.value.status)

        model.resolveTransferNow(account, move = true)
        advanceUntilIdle()

        assertEquals(account, model.profile)
        assertNull(model.state.value.transferOffer)
        assertEquals("guest", storage.file(ProfileStorage.Item.STORE, account.id).readText())
        assertTrue(storage.isEmpty(AccountProfile.GUEST_ID))
        assertTrue(settings.isGuestTransferred())
        assertEquals(listOf(AccountProfile.guest, account), profiles.opened)

        // Signing out and in again returns to the account without a second question.
        model.signOutNow()
        advanceUntilIdle()
        profiles.learningData = true
        model.signInNow(context, SignInProvider.GOOGLE)
        advanceUntilIdle()
        assertNull(model.state.value.transferOffer)
        assertEquals(account, model.profile)
    }

    @Test
    fun keepingGuestDataLeavesItWithTheGuest() = runTest(dispatcher) {
        val model = model()
        model.restore()
        profiles.learningData = true
        gateway.identity = identity
        gateway.stored = credentials()
        model.signInNow(context, SignInProvider.GOOGLE)
        advanceUntilIdle()

        model.resolveTransferNow(account, move = false)
        advanceUntilIdle()

        assertEquals(account, model.profile)
        assertEquals("guest", storage.file(ProfileStorage.Item.STORE, AccountProfile.GUEST_ID).readText())
        assertFalse(settings.isGuestTransferred())
    }

    @Test
    fun cancellingAtTheTransferQuestionEndsTheNewCloudSession() = runTest(dispatcher) {
        val model = model()
        model.restore()
        profiles.learningData = true
        gateway.identity = identity
        gateway.stored = credentials()
        model.signInNow(context, SignInProvider.GOOGLE)
        advanceUntilIdle()

        model.cancelSignInNow()
        advanceUntilIdle()

        assertNull(model.state.value.transferOffer)
        assertTrue(gateway.signedOut)
        assertEquals(AccountProfile.guest, model.profile)
        assertEquals(listOf(AccountProfile.guest), profiles.opened)
    }

    @Test
    fun theAccountDoesNotChangeWhileTheCatalogDownloads() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        catalogBusy = true

        model.signOutNow()
        model.deleteLocalDataNow()
        model.switchAccount(context)
        advanceUntilIdle()

        assertEquals(account, model.profile)
        assertEquals(listOf(account), profiles.opened)
        assertFalse(gateway.signedOut)
        assertEquals(0, gateway.browserSignOuts)
        val busy = LocalizableMessage(AccountModel.CATALOG_BUSY_MESSAGE)
        assertEquals(AccountStatus.Error(busy, account), model.state.value.status)
        assertTrue(storage.filesRoot(account.id).exists())

        // The guard lifts with the download; the next action clears the message.
        catalogBusy = false
        model.signOutNow()
        advanceUntilIdle()
        assertEquals(AccountProfile.guest, model.profile)
        assertNull(model.state.value.message)
    }

    @Test
    fun aGuestCannotSignInWhileTheCatalogDownloads() = runTest(dispatcher) {
        val model = model()
        model.restore()
        gateway.identity = identity
        gateway.stored = credentials()
        catalogBusy = true

        model.signInNow(context, SignInProvider.GOOGLE)
        advanceUntilIdle()

        assertFalse(gateway.signInStarted)
        assertEquals(AccountProfile.guest, model.profile)
        assertEquals(
            AccountStatus.Error(LocalizableMessage(AccountModel.CATALOG_BUSY_MESSAGE), AccountProfile.guest),
            model.state.value.status,
        )
    }

    @Test
    fun deletingLocalDataRemovesTheAccountProfileAndReturnsToTheGuest() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        assertTrue(storage.filesRoot(account.id).exists())

        model.deleteLocalDataNow()
        advanceUntilIdle()

        assertEquals(AccountProfile.guest, model.profile)
        assertTrue(gateway.signedOut)
        assertFalse(storage.filesRoot(account.id).exists())
        assertTrue(storage.isEmpty(account.id))
        assertEquals(listOf(account, AccountProfile.guest), profiles.opened)
    }

    @Test
    fun consentToCloudAnalysisStaysWithItsAccountAndIsDeletedWithIt() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        settings.setCloudAnalysisEnabled(true)

        model.signOutNow()
        advanceUntilIdle()
        assertFalse(settings.isCloudAnalysisEnabled.first())

        gateway.identity = identity
        model.signIn(context, SignInProvider.GOOGLE)
        advanceUntilIdle()
        assertEquals(account, model.profile)
        assertTrue("a returning learner is not asked again", settings.isCloudAnalysisEnabled.first())

        model.deleteAccountNow()
        advanceUntilIdle()
        model.signIn(context, SignInProvider.GOOGLE)
        advanceUntilIdle()
        assertEquals(account, model.profile)
        assertFalse("the consent is deleted with the account", settings.isCloudAnalysisEnabled.first())
    }

    @Test
    fun deletingTheAccountRemovesItsLocalDataAfterTheServerConfirmed() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        gateway.deletionFailure = AccountSessionException(AccountSessionError.NOT_DELETED)

        model.deleteAccountNow()
        advanceUntilIdle()
        assertEquals(account, model.profile)
        assertTrue(storage.filesRoot(account.id).exists())
        assertEquals(LocalizableMessage(AccountSessionError.NOT_DELETED.userMessage), model.state.value.message)

        gateway.deletionFailure = null
        model.deleteAccountNow()
        advanceUntilIdle()
        assertEquals(AccountProfile.guest, model.profile)
        assertFalse(storage.filesRoot(account.id).exists())
        assertNull(settings.activeProfile.first())
        assertNull(model.state.value.message)
    }

    /** R4-PAR-01: the files stayed for good, and the message did not say that they had. */
    @Test
    fun filesOfADeletedAccountThatStayAreDeletedAtTheNextLaunch() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        val stuck = undeletableFile()

        model.deleteAccountNow()
        advanceUntilIdle()

        assertEquals(AccountProfile.guest, model.profile)
        assertEquals("the guest is open", AccountProfile.guest, profiles.activeProfile)
        assertNull("the guest is active after a restart too", settings.activeProfile.first())
        assertTrue(stuck.exists())
        assertEquals(R.string.the_account_is_deleted_its_data_on_this_device_will_be, model.state.value.notice)
        assertEquals("nothing to retry", AccountStatus.SignedOut, model.state.value.status)

        // The files still cannot be deleted: the app opens all the same and tries again next time.
        relaunch()
        assertTrue(stuck.exists())
        assertEquals(AccountProfile.guest, profiles.activeProfile)

        stuck.parentFile?.setWritable(true)
        profiles.onOpen = { assertFalse("deleted before a profile opens", storage.filesRoot(account.id).exists()) }
        relaunch()
        assertEquals(emptySet<String>(), settings.profilesWithFilesToDelete())
    }

    /** R4-PAR-01: the app ends while the screens of the deleted account are still on their way out. */
    @Test
    fun launchAfterAnInterruptedDeletionOpensTheGuest() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        settings.setCloudAnalysisEnabled(true)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        screens.gone = CompletableDeferred()
        val deletion = launch { model.deleteAccountNow() }
        advanceUntilIdle()
        assertEquals("the switch has not begun", account, profiles.activeProfile)
        assertNull("the cloud session has ended", gateway.stored)
        deletion.cancelAndJoin()

        relaunch()
        assertEquals(AccountProfile.guest, profiles.activeProfile)
        assertNull(settings.activeProfile.first())
        assertFalse(settings.isCloudAnalysisEnabled.first())
        assertFalse(storage.filesRoot(account.id).exists())
        assertEquals(emptySet<String>(), settings.profilesWithFilesToDelete())
    }

    @Test
    fun localDataThatStaysIsNotReportedAsADeletedAccount() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        val stuck = undeletableFile()

        model.deleteLocalDataNow()
        advanceUntilIdle()

        assertEquals(AccountProfile.guest, profiles.activeProfile)
        assertNull(settings.activeProfile.first())
        assertEquals(R.string.android_local_account_data_removed_at_next_launch, model.state.value.notice)

        stuck.parentFile?.setWritable(true)
        relaunch()
        assertFalse(storage.filesRoot(account.id).exists())
    }

    @Test
    fun signingInAgainKeepsTheFilesThatWereDueForDeletion() = runTest(dispatcher) {
        settings.setActiveProfile(account)
        gateway.stored = credentials()
        val model = model()
        model.restore()
        advanceUntilIdle()
        val stuck = undeletableFile()
        model.deleteAccountNow()
        advanceUntilIdle()
        stuck.parentFile?.setWritable(true)

        gateway.identity = identity
        model.signInNow(context, SignInProvider.GOOGLE)
        advanceUntilIdle()
        assertEquals(account, model.profile)
        assertNull("the next action clears the notice", model.state.value.notice)
        model.signOutNow()
        advanceUntilIdle()

        relaunch()
        assertTrue(stuck.exists())
    }

    /** A book file of the account in a folder that refuses deletion. */
    private fun undeletableFile(): File {
        val file = File(storage.file(ProfileStorage.Item.LIBRARY, account.id), "book.txt")
        file.parentFile?.mkdirs()
        file.writeText("text")
        assertTrue(file.parentFile?.setWritable(false) == true)
        return file
    }

    /** A new process on the same files. */
    private suspend fun TestScope.relaunch() {
        profiles.activeProfile = null
        model().restore()
        advanceUntilIdle()
    }

    /** R4-PAR-01: a screen that asked for its profile between the close and the next open ended the app. */
    @Test
    fun theProfileClosesOnlyAfterItsScreensAreGone() = runTest(dispatcher) {
        val model = model()
        model.restore()
        advanceUntilIdle()
        val gone = CompletableDeferred<Unit>()
        screens.gone = gone

        model.resolveTransfer(account, move = true)
        advanceUntilIdle()
        assertEquals("the screens are still on their way out", 0, profiles.closed)
        assertEquals("guest", storage.file(ProfileStorage.Item.STORE, AccountProfile.GUEST_ID).readText())

        gone.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, profiles.closed)
        assertEquals("guest", storage.file(ProfileStorage.Item.STORE, account.id).readText())
        assertTrue(screens.shown)
    }

    /** An activity built during a switch blocks the main thread in `restore`, the thread the switch ends on. */
    @Test
    fun anActivityCreatedDuringASwitchDoesNotWaitForIt() = runTest(dispatcher) {
        val model = model()
        model.restore()
        advanceUntilIdle()
        val gone = CompletableDeferred<Unit>()
        screens.gone = gone
        model.resolveTransfer(account, move = false)
        advanceUntilIdle()

        val restored = launch { model.restore() }
        runCurrent()
        assertTrue(restored.isCompleted)
        assertEquals("the switch opens the profile itself", listOf(AccountProfile.guest), profiles.opened)

        gone.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(AccountProfile.guest, account), profiles.opened)
    }

    @Test
    fun aFailedTransferShowsTheScreensOfTheGuestWithTheError() = runTest(dispatcher) {
        val model = model()
        model.restore()
        advanceUntilIdle()
        settings.markGuestTransferred()

        model.resolveTransfer(account, move = true)
        advanceUntilIdle()

        assertEquals(AccountProfile.guest, model.profile)
        assertEquals("guest", storage.file(ProfileStorage.Item.STORE, AccountProfile.GUEST_ID).readText())
        assertEquals(ProfileStorageException.AlreadyTransferred().localizableMessage, model.state.value.message)
        assertTrue(screens.shown)
    }

    @Test
    fun displayNameAndInitialsFallBackToTheEmail() {
        assertEquals("Anna B", account.displayName)
        assertEquals("AB", account.initials)
        val emailOnly = AccountProfile.google("1", "zoe@example.com", null)
        assertEquals("zoe@example.com", emailOnly.displayName)
        assertEquals("Z", emailOnly.initials)
        assertEquals("Google", AccountProfile.google("1", null, null).displayName)
    }

    /** The cloud as a script: what the next sign-in returns, what is stored, whether a tab is waiting. */
    private class FakeGateway : AccountGateway {
        var identity: AccountIdentity? = null

        /** The providers the sign-ins were asked for, in order. */
        val asked = ArrayList<SignInProvider>()
        var failure: Exception? = null
        var signOutFailure: Exception? = null
        var deletionFailure: Exception? = null
        var stored: AccountCredentials? = null
        var hold: CompletableDeferred<Unit>? = null
        var signInStarted = false
        var signedOut = false
        var browserSignOuts = 0

        override suspend fun signIn(context: Context, provider: SignInProvider): AccountIdentity {
            signInStarted = true
            asked += provider
            hold?.await()
            failure?.let { throw it }
            return checkNotNull(identity) { "No identity scripted" }
        }

        override suspend fun deleteAccount() {
            deletionFailure?.let { throw it }
            stored = null
        }

        override suspend fun signOut() {
            signedOut = true
            stored = null
            signOutFailure?.let { throw it }
        }

        override suspend fun credentials(): AccountCredentials? = stored

        override fun signOutOfBrowser(context: Context) {
            browserSignOuts += 1
        }

        override fun cancelSignIn() {
            hold?.cancel()
        }
    }

    /** Opening a profile creates its store file, as the real scope creates `default.db`. */
    private class FakeProfileScopes(
        private val storage: ProfileStorage,
        private val screens: FakeProfileScreens,
    ) : ProfileScopes {
        val opened = mutableListOf<AccountProfile>()
        var closed = 0
        var learningData = false
        var onOpen: () -> Unit = {}
        override var activeProfile: AccountProfile? = null

        override fun open(profile: AccountProfile) {
            check(activeProfile == null) { "A profile is already open" }
            onOpen()
            activeProfile = profile
            opened += profile
            storage.file(ProfileStorage.Item.STORE, profile.id).let {
                it.parentFile?.mkdirs()
                if (!it.exists()) it.writeText(profile.id)
            }
        }

        override fun close() {
            check(activeProfile != null) { "No profile is open" }
            check(!screens.shown) { "The screens still use the profile" }
            activeProfile = null
            closed += 1
        }

        override suspend fun hasLearningData(): Boolean = learningData
    }

    private class FakeProfileScreens : ProfileScreens {
        var shown = true
        var gone: CompletableDeferred<Unit>? = null

        override suspend fun close() {
            gone?.await()
            shown = false
        }

        override fun open() {
            shown = true
        }
    }
}
