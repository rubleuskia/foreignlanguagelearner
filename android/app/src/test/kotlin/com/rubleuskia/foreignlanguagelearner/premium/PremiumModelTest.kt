package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Activity
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import com.rubleuskia.foreignlanguagelearner.network.cloud.PurchaseProblem
import com.rubleuskia.foreignlanguagelearner.network.cloud.PurchaseProblemException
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
import java.net.UnknownHostException
import java.util.UUID

/** Buying Premium with a stand-in Google Play and backend (`PremiumModelTests` on iOS). */
@OptIn(ExperimentalCoroutinesApi::class)
class PremiumModelTest {
    private val store = FakePurchaseStore()
    private val backend = FakePremiumBackend()
    private val gate = PersonalBookGate(backend)
    private val activity = Activity()

    private fun check(block: suspend TestScope.(PremiumModel) -> Unit) = runTest(UnconfinedTestDispatcher()) {
        block(PremiumModel(store, backend, backgroundScope))
    }

    private fun bought(vararg purchases: StorePurchase): Result<PurchaseOutcome> =
        Result.success(PurchaseOutcome.Bought(purchases.toList()))

    private val PremiumModel.message get() = state.value.message
    private suspend fun PremiumModel.buyYearly() = buyNow(activity, state.value.plans.first())
    private fun text(id: Int) = PremiumMessage.Text(id)

    @Test fun freeAccountReachesTheLimitAndAPurchaseLiftsIt() = check { model ->
        assertEquals(LibraryLimit.PERSONAL_BOOKS, gate.obstacle())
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
        assertNull(gate.obstacle())
        gate.claim(UUID.randomUUID())
        // An active subscription cannot be bought twice.
        model.buyNow(activity, plan)
        assertEquals(1, store.boughtFor.size)
    }

    /** Own audio and text are synchronized only with Premium: a free account is stopped before it chooses files. */
    @Test fun synchronizingOwnFilesNeedsPremium() = check { model ->
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, gate.alignmentObstacle())
        assertEquals(
            "Synchronizing your own audio and text is part of Premium.",
            LibraryLimit.PREMIUM_REQUIRED.userMessage,
        )
        model.load()
        store.outcome = bought(testPurchase("token"))
        model.buyYearly()
        assertNull(gate.alignmentObstacle())
    }

    /** A free place does not help, and a used up one does not matter: synchronization takes none. */
    @Test fun freePlacesDoNotDecideAboutSynchronization() = runTest {
        val roomy = object : PremiumBackend by backend {
            override suspend fun allowance() = backend.allowance()?.copy(
                personalBooks = LibraryAllowance.Shelf(3, 0, 3),
            )
        }
        assertNull(PersonalBookGate(roomy).obstacle())
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, PersonalBookGate(roomy).alignmentObstacle())
        backend.premium = true
        assertNull(gate.alignmentObstacle())
    }

    @Test fun anOperatorAndAnUnreachableBackendAreNotStoppedBeforeChoosingFiles() = runTest {
        backend.operator = true
        assertNull(gate.alignmentObstacle())
        assertNull(gate.obstacle())
        backend.operator = false
        // The server decides anyway when the files are sent.
        backend.unreachable = IOException("offline")
        assertNull(gate.alignmentObstacle())
        assertNull(gate.obstacle())
        backend.unreachable = null
        backend.signedIn = false
        assertEquals(LibraryLimit.SIGN_IN_REQUIRED, gate.alignmentObstacle())
    }

    /**
     * "Keep this book for free": a catalog book that Premium added takes a free place with the request that adds a
     * book from the catalog. It does not need Premium to be on sale, and a failure is the message of the page.
     */
    @Test fun keepingACatalogBookTakesAFreePlaceAndAFailureIsTold() = check { model ->
        backend.onSale = false
        backend.catalogPlaces = 1
        model.load()
        assertTrue(model.state.value.hasFreeCatalogPlace)

        backend.unreachable = UnknownHostException("offline")
        model.keepCatalogBookNow("lalka")
        assertEquals(emptyList<String>(), backend.kept)
        assertEquals(
            PremiumMessage.Failure(LocalizableMessage("No network connection. Check the connection and try again.")),
            model.message,
        )
        assertFalse(model.state.value.busy)

        backend.unreachable = null
        model.keepCatalogBookNow("lalka")
        assertEquals(listOf("lalka"), backend.kept)
        assertNull(model.message)
        assertEquals(listOf("lalka"), model.state.value.allowance?.freeCatalogBooks)
        assertFalse(model.state.value.hasFreeCatalogPlace)

        // The places ran out on another device meanwhile.
        model.keepCatalogBookNow("faraon")
        assertEquals(
            PremiumMessage.Failure(LocalizableMessage(LibraryLimit.CATALOG_BOOKS.userMessage)),
            model.message,
        )
        assertEquals(listOf("lalka"), backend.kept)
        // With Premium there is nothing to keep.
        backend.premium = true
        model.load()
        assertFalse(model.state.value.hasFreeCatalogPlace)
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

    @Test fun guestIsAskedToSignInBeforeAddingABook() = check { model ->
        backend.signedIn = false
        model.load()
        assertFalse(model.state.value.signedIn)
        assertEquals(LibraryLimit.SIGN_IN_REQUIRED, gate.obstacle())
        val refused = runCatching { gate.claim(UUID.randomUUID()) }.exceptionOrNull()
        assertEquals(LibraryLimit.SIGN_IN_REQUIRED, (refused as LibraryLimitException).limit)
    }
}
