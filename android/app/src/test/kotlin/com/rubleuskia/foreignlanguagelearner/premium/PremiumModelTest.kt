package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Activity
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import com.rubleuskia.foreignlanguagelearner.network.cloud.PurchaseProblem
import com.rubleuskia.foreignlanguagelearner.network.cloud.PurchaseProblemException
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate.Purpose
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Buying Premium with a stand-in Google Play and backend (`PremiumModelTests` on iOS). */
@OptIn(ExperimentalCoroutinesApi::class)
class PremiumModelTest {
    private val store = FakePurchaseStore()
    private val backend = FakePremiumBackend()
    private val gate = PersonalBookGate(backend, backend)
    private val activity = Activity()

    private fun check(block: suspend TestScope.(PremiumModel) -> Unit) = runTest(UnconfinedTestDispatcher()) {
        block(PremiumModel(store, backend, backgroundScope))
    }

    private fun bought(vararg purchases: StorePurchase): Result<PurchaseOutcome> =
        Result.success(PurchaseOutcome.Bought(purchases.toList()))

    private val PremiumModel.message get() = state.value.message
    private suspend fun PremiumModel.buyYearly() = buyNow(activity, state.value.plans.first())
    private suspend fun refusal(): LibraryLimit? =
        (runCatching { gate.claim() }.exceptionOrNull() as LibraryLimitException?)?.limit

    private fun text(id: Int) = PremiumMessage.Text(id)

    @Test fun freeAccountReachesTheLimitAndAPurchaseLiftsIt() = check { model ->
        assertEquals(LibraryLimit.PERSONAL_BOOKS, gate.obstacle(Purpose.BOOK))
        assertEquals(LibraryLimit.PERSONAL_BOOKS, refusal())
        model.load()
        assertFalse(model.state.value.premium)
        assertEquals(listOf(PremiumPeriod.YEAR, PremiumPeriod.MONTH), model.state.value.plans.map { it.period })
        val plan = model.state.value.plans.first()
        store.outcome = bought(testPurchase("token"))
        model.buyYearly()
        assertTrue(model.state.value.premium)
        assertNull(model.message)
        assertEquals(TEST_PRODUCT, model.state.value.managedProduct)
        assertEquals(listOf(TEST_ACCOUNT), store.boughtFor)
        assertEquals(listOf("token"), backend.activated)
        assertNull(gate.obstacle(Purpose.BOOK))
        gate.claim()
        // An active subscription cannot be bought twice.
        model.buyNow(activity, plan)
        assertEquals(1, store.boughtFor.size)
    }

    /** Own audio and text are synchronized only with Premium: a free account is stopped before it chooses files. */
    /** The page shows what is used of the hours and of the cloud storage; without that answer it is still a page. */
    @Test fun theUsageComesWithThePageAndItsFailureIsNotThePages() = check { model ->
        model.load()
        assertEquals(testUsage, model.state.value.usage)
        assertEquals(testLimits, model.state.value.allowance?.limits)
        // A book was deleted from the cloud: only the usage is read again.
        val freed = testUsage.copy(storageBytes = testUsage.storageBytes.copy(used = 0))
        backend.usage = freed
        val asked = backend.asked
        model.loadUsage()
        assertEquals(freed, model.state.value.usage)
        assertEquals(asked, backend.asked)

        backend.usage = null
        model.load()
        assertNull(model.state.value.usage)
        assertFalse(model.state.value.loadFailed)
        assertNull(model.message)
        assertNotNull(model.state.value.allowance)
    }

    @Test fun anOperatorAndAGuestAreNotAskedAboutUsage() = check { model ->
        backend.operator = true
        model.load()
        assertNull(model.state.value.usage)
        backend.operator = false
        backend.signedIn = false
        model.load()
        assertEquals(0, backend.usageAsked)
    }

    @Test fun synchronizingOwnFilesNeedsPremium() = check { model ->
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, gate.obstacle(Purpose.SYNCHRONIZATION))
        assertEquals(
            "Synchronizing your own audio and text is part of Premium.",
            LibraryLimit.PREMIUM_REQUIRED.userMessage,
        )
        model.load()
        store.outcome = bought(testPurchase("token"))
        model.buyYearly()
        assertNull(gate.obstacle(Purpose.SYNCHRONIZATION))
    }

    @Test fun anOperatorAndAnUnreachableBackendAreNotStoppedBeforeChoosingFiles() = runTest {
        backend.operator = true
        assertNull(gate.obstacle(Purpose.SYNCHRONIZATION))
        assertNull(gate.obstacle(Purpose.BOOK))
        backend.operator = false
        // The server decides anyway when the files are sent.
        backend.unreachable = IOException("offline")
        assertNull(gate.obstacle(Purpose.SYNCHRONIZATION))
        assertNull(gate.obstacle(Purpose.BOOK))
        backend.unreachable = null
        backend.signedIn = false
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, gate.obstacle(Purpose.SYNCHRONIZATION))
    }

    /** The entry points ask the device alone: a guest and a known absence of Premium lead to its page at once. */
    @Test fun theDeviceKnowsWhomTheImportWouldStop() = runTest {
        for (purpose in Purpose.entries) {
            backend.signedIn = true
            backend.known = false
            assertEquals(purpose.limit, gate.knownObstacle(purpose))
            backend.known = true
            assertNull(gate.knownObstacle(purpose))
            // An operator, or no answer yet: the import opens and asks itself.
            backend.known = null
            assertNull(gate.knownObstacle(purpose))
            backend.signedIn = false
            assertEquals(purpose.limit, gate.knownObstacle(purpose))
        }
        assertEquals(0, backend.asked)
    }

    /** The import runs without a connection too: the last known Premium is enough, and nothing else is. */
    @Test fun withoutAConnectionTheLastKnownPremiumLetsTheBookIn() = runTest {
        backend.unreachable = IOException("offline")
        backend.known = true
        gate.claim()
        for (known in listOf(false, null)) {
            backend.known = known
            assertEquals("offline", runCatching { gate.claim() }.exceptionOrNull()?.message)
        }
        // An answer counts more than what the device knew.
        backend.unreachable = null
        backend.known = true
        assertEquals(LibraryLimit.PERSONAL_BOOKS, refusal())
        backend.operator = true
        gate.claim()
    }

    /** The row in Settings asks for the state alone, and a failure leaves what was known. */
    @Test fun settingsLearnWhetherPremiumIsActive() = check { model ->
        backend.premium = true
        model.refresh()
        assertTrue(model.state.value.premium)
        assertEquals(emptyList<PremiumPlan>(), model.state.value.plans)
        backend.unreachable = IOException("offline")
        model.refresh()
        assertTrue(model.state.value.premium)
        assertNull(model.message)
        backend.signedIn = false
        model.refresh()
        assertFalse(model.state.value.premium)
    }

    /** LIVE-06: until the backend answers, not until the prices load; a failure and a guest wait for nothing. */
    @Test fun theModelIsLoadingUntilTheBackendAnswers() = runTest(UnconfinedTestDispatcher()) {
        for (failure in listOf(null, IOException("offline"))) {
            val answer = CompletableDeferred<Unit>()
            val slow = object : PremiumBackend by backend {
                override suspend fun allowance(): LibraryAllowance? {
                    answer.await()
                    return if (failure == null) backend.allowance() else throw failure
                }
            }
            val model = PremiumModel(store, slow, backgroundScope)
            val load = launch { model.load() }
            assertTrue(model.state.value.loading)
            assertNull(model.state.value.allowance)
            answer.complete(Unit)
            load.join()
            assertFalse(model.state.value.loading)
            assertEquals(failure != null, model.state.value.loadFailed)
        }
        backend.signedIn = false
        assertFalse(PremiumModel(store, backend, backgroundScope).also { it.load() }.state.value.loading)
    }

    @Test fun cancelledPendingAndFailedPurchasesChangeNothing() = check { model ->
        model.load()
        model.buyYearly()
        assertNull(model.message)
        store.outcome = bought(testPurchase("pending", pending = true))
        model.buyYearly()
        assertEquals(text(R.string.the_purchase_is_waiting_for_approval_premium_turns_on_after), model.message)
        store.outcome = Result.failure(StoreUnavailableException("no Play Store"))
        model.buyYearly()
        assertEquals(text(R.string.android_google_play_unavailable), model.message)
        assertFalse(model.state.value.premium || model.state.value.unconfirmed || model.state.value.busy)
        assertEquals(emptyList<String>(), backend.activated)
    }

    @Test fun refusedPurchaseIsExplainedAndNotOfferedForAnotherCheck() = check { model ->
        model.load()
        store.outcome = bought(testPurchase("token"))
        backend.failure = PurchaseProblemException(PurchaseProblem.REJECTED)
        model.buyYearly()
        assertEquals(text(R.string.android_google_play_did_not_confirm), model.message)
        backend.failure = PurchaseProblemException(PurchaseProblem.OTHER_ACCOUNT)
        model.buyYearly()
        assertEquals(text(R.string.this_subscription_was_bought_for_another_account_sign_in), model.message)
        assertFalse(model.state.value.premium || model.state.value.unconfirmed)
    }

    @Test fun paidPurchaseSurvivesAnOutage() = check { model ->
        model.load()
        store.outcome = bought(testPurchase("token"))
        store.current = listOf(testPurchase("token"))
        backend.failure = IOException("offline")
        model.buyYearly()
        assertTrue(model.state.value.unconfirmed)
        assertFalse(model.state.value.premium)
        backend.failure = null
        model.retryNow()
        assertTrue(model.state.value.premium)
        assertFalse(model.state.value.unconfirmed)
        assertNull(model.message)
    }

    @Test fun launchReportsMissedPurchasesOfThisAccountOnly() = check { model ->
        store.current = listOf(
            testPurchase("foreign", account = "other"),
            testPurchase("waiting", pending = true),
            testPurchase("old", unfinished = false),
        )
        backend.signedIn = false
        model.recover()
        assertEquals(emptyList<String>(), backend.activated)
        backend.signedIn = true
        backend.failure = IOException("offline")
        model.recover()
        backend.failure = null
        model.recover()
        assertEquals("a failed report is repeated", listOf("old", "old"), backend.activated)
        assertTrue(model.state.value.premium)
        // Nothing to repeat while the backend already knows it.
        model.recover()
        assertEquals(2, backend.activated.size)
        // An approved payment and a purchase made in Google Play itself, which names no account.
        store.current = listOf(testPurchase("waiting"), testPurchase("outside", account = null))
        model.recover()
        assertEquals(listOf("waiting", "outside"), backend.activated.drop(2))
    }

    @Test fun aChangeReportedWhileTheAppRunsReachesTheBackend() = check { model ->
        backend.premium = true
        model.load()
        model.recover()
        assertTrue(model.state.value.premium)
        backend.paid = false
        store.updates.emit(testPurchase("foreign", account = "other"))
        store.updates.emit(testPurchase("ended"))
        assertEquals(listOf("ended"), backend.activated)
        assertFalse(model.state.value.premium)
    }

    @Test fun restoreFindsThePurchaseOrSaysWhyNot() = check { model ->
        model.load()
        model.restoreNow()
        assertEquals(text(R.string.android_no_active_premium), model.message)
        store.current = listOf(testPurchase("foreign", account = "other"))
        model.restoreNow()
        assertEquals(text(R.string.this_subscription_was_bought_for_another_account_sign_in), model.message)
        assertEquals(emptyList<String>(), backend.activated)
        store.current += testPurchase("mine")
        model.restoreNow()
        assertTrue(model.state.value.premium)
        assertNull(model.message)
    }

    @Test fun nothingIsSoldUntilTheBackendOffersItOrWithoutGooglePlay() = check { model ->
        backend.onSale = false
        model.load()
        assertFalse(model.state.value.onSale)
        assertEquals(emptyList<PremiumPlan>(), model.state.value.plans)
        model.buyNow(activity, store.plans(listOf(TEST_PRODUCT)).first())
        assertEquals(emptyList<String>(), store.boughtFor)
        backend.onSale = true
        store.failure = StoreUnavailableException("no Play Store")
        model.load()
        assertNotNull(model.state.value.allowance)
        assertEquals(text(R.string.android_google_play_unavailable), model.message)
        assertTrue(model.state.value.loadFailed)
        store.failure = null
        model.load()
        assertFalse(model.state.value.loadFailed)
        assertEquals(2, model.state.value.plans.size)
    }

    @Test fun subscriptionBoughtElsewhereHasNothingToManageHere() = check { model ->
        backend.premium = true
        model.load()
        assertTrue(model.state.value.premium)
        assertNull(model.state.value.managedProduct)
        store.current = listOf(testPurchase("mine"))
        model.load()
        assertEquals(TEST_PRODUCT, model.state.value.managedProduct)
    }

    @Test fun aGuestIsLedToPremiumBeforeAddingABook() = check { model ->
        backend.signedIn = false
        model.load()
        assertFalse(model.state.value.signedIn)
        assertEquals(LibraryLimit.PERSONAL_BOOKS, gate.obstacle(Purpose.BOOK))
        assertEquals(LibraryLimit.PERSONAL_BOOKS, refusal())
    }
}
