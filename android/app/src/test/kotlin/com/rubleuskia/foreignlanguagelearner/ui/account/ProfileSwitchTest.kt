package com.rubleuskia.foreignlanguagelearner.ui.account

import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.ForeignLanguageLearnerApp
import com.rubleuskia.foreignlanguagelearner.MainActivity
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The whole app, its real profiles included, while the account changes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = ForeignLanguageLearnerApp::class, qualifiers = "en")
class ProfileSwitchTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val account = AccountProfile.google(subject = "107", email = "a@example.com", name = "Anna B")
    private val slowWork = CompletableDeferred<Unit>()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var profiles: ProfileScopeManager
    private lateinit var model: AccountModel

    @Before
    fun setUp() {
        scenario = ActivityScenario.launch(
            Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java),
        )
        scenario.onActivity {
            profiles = it.profileScopeManager
            model = ViewModelProvider(it)[AccountViewModel::class.java].account
        }
    }

    @After
    fun tearDown() {
        slowWork.complete(Unit)
        scenario.close()
    }

    private fun shows(tag: String): Boolean =
        compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun await(tag: String) = compose.waitUntil(TIMEOUT) { shows(tag) }

    private fun tap(tag: String) {
        await(tag)
        compose.onAllNodes(hasTestTag(tag))[0].performClick()
    }

    /** The profile closes only after its work ended, so the switch stops half-way until [slowWork] completes. */
    private fun holdTheProfileOpen() {
        checkNotNull(profiles.active.value).scope.launch { withContext(NonCancellable) { slowWork.await() } }
    }

    /** The switch ends on the main thread, which runs only while the test waits for it to be idle. */
    private fun awaitProfile(profile: AccountProfile?) = compose.waitUntil(TIMEOUT) {
        compose.waitForIdle()
        profiles.active.value?.profile == profile
    }

    /** The transfer question answered with "move", the way into an account without a browser. */
    private fun moveGuestIntoTheAccount() = compose.runOnUiThread { model.resolveTransfer(account, move = true) }

    /** R4-PAR-01 */
    @Test
    fun aTapOnAnotherTabDuringTheSwitchDoesNotEndTheApp() {
        tap("library.settings")
        await("account.open")
        holdTheProfileOpen()
        moveGuestIntoTheAccount()
        awaitProfile(null)

        if (shows("tab.activity")) tap("tab.activity")
        compose.waitForIdle()
        await("account.switching")

        slowWork.complete(Unit)
        awaitProfile(account)
        tap("tab.activity")
        compose.waitForIdle()
    }

    @Test
    fun theLearnerStaysOnTheAccountPageAndSeesTheResult() {
        tap("library.settings")
        tap("account.open")
        await("account.screen")

        moveGuestIntoTheAccount()
        awaitProfile(account)
        await("account.signed-in")
        assertTrue("the account page stays open", shows("account.screen"))

        tap("account.sign-out")
        tap("account.sign-out.confirm")
        awaitProfile(AccountProfile.guest)
        await("account.guest")
        assertTrue("the account page stays open", shows("account.screen"))

        // The guest's data moves once: the refusal shows on the same page.
        moveGuestIntoTheAccount()
        await("account.message")
        assertTrue(shows("account.screen"))
        assertEquals(AccountProfile.guest, profiles.active.value?.profile)

        tap("nav.back")
        await("settings.screen")
        tap("nav.back")
        await("library.settings")
    }

    @Test
    fun deletingTheDataOfTheAccountLeavesNothingOfItBehind() {
        tap("tab.activity")
        tap("library.settings")
        moveGuestIntoTheAccount()
        awaitProfile(account)
        val files = ApplicationProvider.getApplicationContext<ForeignLanguageLearnerApp>().filesDir
            .resolve("Profiles/${account.id}")
        compose.waitUntil(TIMEOUT) { files.resolve("default.db").exists() }

        tap("tab.activity")
        tap("library.settings")
        await("account.delete-local")
        compose.onNodeWithTag("account.delete-local").performScrollTo().performClick()
        tap("account.delete-local.confirm")
        awaitProfile(AccountProfile.guest)
        await("account.guest")
        assertFalse(files.exists())
    }

    /** The activity is built on the thread that the switch needs to finish. */
    @Test
    fun aRotationDuringTheSwitchDoesNotBlockIt() {
        tap("library.settings")
        await("account.open")
        holdTheProfileOpen()
        moveGuestIntoTheAccount()
        awaitProfile(null)

        scenario.recreate()
        await("account.switching")
        slowWork.complete(Unit)

        awaitProfile(account)
        await("account.signed-in")
        assertTrue(shows("settings.screen"))
    }

    /** The browser of the sign-in still covers the app when the account opens. */
    @Test
    fun aSwitchBehindAnotherAppRebuildsTheScreensOnReturn() {
        tap("tab.activity")
        tap("library.settings")
        await("account.open")
        val guest = profiles.active.value
        scenario.moveToState(Lifecycle.State.CREATED)

        scenario.onActivity { model.resolveTransfer(account, move = true) }
        val limit = System.currentTimeMillis() + TIMEOUT
        while (profiles.active.value?.profile != account && System.currentTimeMillis() < limit) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(POLL_MILLIS)
        }
        assertEquals(account, profiles.active.value?.profile)
        assertFalse(checkNotNull(guest).scope.isActive)

        scenario.moveToState(Lifecycle.State.RESUMED)
        await("account.signed-in")
        tap("tab.activity")
        tap("tab.library")
        compose.waitForIdle()
    }

    private companion object {
        const val TIMEOUT = 15_000L
        const val POLL_MILLIS = 20L
    }
}
