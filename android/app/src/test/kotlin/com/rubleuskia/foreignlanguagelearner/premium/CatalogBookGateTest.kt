package com.rubleuskia.foreignlanguagelearner.premium

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess
import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess.State
import com.rubleuskia.foreignlanguagelearner.core.premium.ModelRequests
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.book.BookDetailViewModel
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import com.rubleuskia.foreignlanguagelearner.ui.premium.BookGateState
import com.rubleuskia.foreignlanguagelearner.ui.premium.BookGateViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.UUID

/**
 * Catalog books that were added with Premium close when it has ended: what the backend says is kept with the profile
 * of its account, a book is decided by what the device knows, and a closed one asks the backend first.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CatalogBookGateTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val fake = FakePremiumBackend()
    private val first by lazy { MemoryProfile(folder.newFolder("first")) }
    private val second by lazy { MemoryProfile(folder.newFolder("second")) }
    private val profiles: ProfileScopeManager by lazy { first.open(second) }
    private var time = NOW
    private val backend by lazy { RecordingPremiumBackend(fake, profiles) { time } }
    private val gate by lazy { CatalogBookGate(backend, profiles, { time }, checkTimeoutMillis = CHECK_MILLIS) }

    @Before
    fun setUp() {
        // The view models run where their work resumes: the profile's stores answer on their own threads.
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        scope.cancel()
        profiles.close()
        Dispatchers.resetMain()
    }

    private suspend fun snapshot(profile: MemoryProfile = first) = profile.settings().premiumSnapshot.first()

    /** What is kept of an answer: with the numbers of the plans, the requests left and whether Premium is sold. */
    private fun ended(free: List<String> = emptyList(), at: Long = NOW) = PremiumSnapshot(
        premium = false,
        freeCatalogBooks = free,
        checkedAt = at,
        clock = at,
        limits = testLimits,
        modelRequests = ModelRequests(100, 12, 88),
        onSale = true,
    )

    private fun paid(until: Long, at: Long = NOW) = PremiumSnapshot(
        premium = true,
        premiumExpiresAt = until,
        freeCatalogBooks = emptyList(),
        checkedAt = at,
        clock = at,
        limits = testLimits,
        modelRequests = ModelRequests(5000, 40, 4960),
        onSale = true,
    )

    private suspend fun book(catalogId: String?): UUID {
        val item = LearningItemEntity(
            id = UUID.randomUUID(),
            title = catalogId ?: "Own",
            mediaKind = "text",
            mediaFilename = "",
            transcriptFilename = "text.txt",
            duration = 0.0,
            sourceLanguageCode = "pl",
            builtinLibraryID = catalogId,
        )
        first.database().learningItems().upsert(item)
        return item.id
    }

    private fun opening(itemID: UUID) = BookGateViewModel(
        SavedStateHandle(mapOf(Route.READER_ITEM_ID to itemID.toString())),
        ProfileServices(profiles),
        gate,
    )

    private suspend fun BookGateViewModel.await(condition: (BookGateState) -> Boolean): BookGateState =
        withTimeout(WAIT_MILLIS) { state.first(condition) }

    // What the backend says is kept, per account.

    @Test
    fun everyAnswerIsKeptForTheOpenAccountAndAnotherAccountDoesNotSeeIt() = runBlocking {
        profiles
        fake.free += "free"
        backend.allowance()
        assertEquals(ended(free = listOf("free")), snapshot(first))

        // Another account signs in on the same device: its profile starts without a snapshot and gets its own.
        profiles.open(AccountProfile.google("2", email = null, name = null))
        assertNull(snapshot(second))
        fake.premium = true
        fake.free.clear()
        time = NOW + 60
        backend.allowance()
        assertEquals(paid(PAID_UNTIL, at = NOW + 60), snapshot(second))
        assertEquals(ended(free = listOf("free")), snapshot(first))
    }

    /** The screens take the numbers of the plans and "on sale" from what the open profile kept, also offline. */
    @Test
    fun theTermsOfTheOpenProfileFollowItsAnswers() = runBlocking {
        profiles
        assertEquals(PremiumTerms(), profiles.premiumTerms().first())
        backend.allowance()
        assertEquals(PremiumTerms(onSale = true, limits = testLimits), profiles.premiumTerms().first())
        // The backend stopped selling Premium to this account.
        fake.onSale = false
        backend.allowance()
        assertEquals(PremiumTerms(onSale = false, limits = testLimits), profiles.premiumTerms().first())
        // Another account on the same device has no answer yet.
        profiles.open(AccountProfile.google("2", email = null, name = null))
        assertEquals(PremiumTerms(), profiles.premiumTerms().first())
    }

    @Test
    fun thePurchaseIsAnAnswerToo() = runBlocking {
        profiles
        backend.allowance()
        assertEquals(false, snapshot()?.premium)
        time = NOW + 5
        assertTrue(backend.activate("token").premium)
        assertEquals(paid(PAID_UNTIL, at = NOW + 5), snapshot())
    }

    @Test
    fun anOperatorHasNoLimitsAndNoSnapshot() = runBlocking {
        profiles
        backend.allowance()
        assertEquals(ended(), snapshot())
        fake.operator = true
        assertNull(backend.allowance())
        assertNull(snapshot())
    }

    @Test
    fun aGuestAFailureAndAnAnswerForAnotherAccountChangeNothing() = runBlocking {
        profiles
        first.settings().setPremiumSnapshot(ended())
        // No connection: what the device knows stands.
        fake.unreachable = IOException("offline")
        assertTrue(runCatching { backend.allowance() }.isFailure)
        assertEquals(ended(), snapshot())
        fake.unreachable = null

        // A guest, or a session that has ended: the backend is not this profile's.
        fake.signedIn = false
        fake.premium = true
        backend.allowance()
        assertEquals(ended(), snapshot())
        fake.signedIn = true

        // The account changed while the answer was on its way: it belongs to neither profile.
        val switching = object : PremiumBackend by fake {
            override suspend fun allowance(): LibraryAllowance? = fake.allowance().also {
                profiles.open(AccountProfile.google("2", email = null, name = null))
            }
        }
        RecordingPremiumBackend(switching, profiles) { time }.allowance()
        assertNull(snapshot(second))
        assertEquals(ended(), snapshot(first))
    }

    // A book is decided by what the device knows.

    @Test
    fun aBookIsDecidedWithoutAskingAndTheClockMovesOn() = runBlocking {
        profiles
        // No snapshot yet: a guest, an operator or an account the backend has not answered about.
        assertEquals(State.OPEN, gate.stored("lalka"))
        first.settings().setPremiumSnapshot(paid(until = NOW + DAY))
        assertEquals(State.OPEN, gate.stored("lalka"))
        assertEquals(State.OPEN, gate.stored(null))

        time = NOW + DAY + CatalogBookAccess.GRACE_SECONDS + 1
        assertEquals(State.NEEDS_CHECK, gate.stored("lalka"))
        assertEquals(time, snapshot()?.clock)
        // The device's clock is set back to reopen the book: the stored clock decides.
        time = NOW
        assertEquals(State.NEEDS_CHECK, gate.stored("lalka"))
        assertEquals(State.OPEN, gate.stored(null))
        assertEquals(0, fake.asked)
    }

    /** The same answer tells the import of own files whether Premium is active. */
    @Test
    fun thePremiumOfTheOpenProfileIsKnownWithoutAsking() = runBlocking {
        val known = StoredPremium(profiles) { time }
        suspend fun premium() = known.states().first()
        assertNull(premium())
        backend.allowance()
        assertEquals(false, premium())
        backend.activate("token")
        assertEquals(true, premium())
        profiles.open(AccountProfile.google("2", email = null, name = null))
        assertNull(premium())
    }

    // A closed book asks the backend first.

    @Test
    fun theAnswerOfTheBackendDecidesAboutAClosedBook() = runBlocking {
        profiles
        first.settings().setPremiumSnapshot(paid(until = NOW - 30 * DAY, at = NOW - 60 * DAY))
        assertEquals(State.NEEDS_CHECK, gate.stored("lalka"))
        // Premium was renewed on another device.
        fake.premium = true
        assertEquals(State.OPEN, gate.checked("lalka"))
        assertEquals(paid(PAID_UNTIL), snapshot())

        // It ended since, and the book is not free.
        fake.premium = false
        first.settings().setPremiumSnapshot(paid(until = NOW - 30 * DAY, at = NOW - 60 * DAY))
        assertEquals(State.PREMIUM_ENDED, gate.checked("lalka"))
        assertEquals(ended(), snapshot())
        // It became free for everyone.
        fake.free += "lalka"
        assertEquals(State.OPEN, gate.checked("lalka"))
    }

    @Test
    fun withoutAnAnswerTheStoredDecisionStands() = runBlocking {
        profiles
        val unchecked = paid(until = NOW - 30 * DAY, at = NOW - 60 * DAY)
        first.settings().setPremiumSnapshot(unchecked)
        fake.premium = true
        fake.unreachable = IOException("offline")
        assertEquals(State.NEEDS_CHECK, gate.checked("lalka"))
        assertEquals(unchecked.seenAt(NOW), snapshot())

        first.settings().setPremiumSnapshot(ended())
        assertEquals(State.PREMIUM_ENDED, gate.checked("lalka"))
        assertEquals(ended(), snapshot())

        // The backend does not answer in time: the learner is not kept waiting.
        val silent = object : PremiumBackend by fake {
            override suspend fun allowance(): LibraryAllowance? = awaitCancellation()
        }
        val recording = RecordingPremiumBackend(silent, profiles) { time }
        val waiting = CatalogBookGate(recording, profiles, { time }, CHECK_MILLIS)
        assertEquals(State.PREMIUM_ENDED, waiting.checked("lalka"))

        // Without an account there is nobody to ask.
        fake.unreachable = null
        fake.signedIn = false
        val asked = fake.asked
        assertEquals(State.PREMIUM_ENDED, gate.checked("lalka"))
        assertEquals(asked, fake.asked)
    }

    @Test
    fun aReturnToTheAppMovesTheClockAndAsksAtMostOnceInTenMinutes() = runBlocking {
        profiles
        first.settings().setPremiumSnapshot(paid(until = NOW + DAY, at = NOW - DAY))
        fake.premium = true
        gate.foreground()
        assertEquals(1, fake.asked)
        assertEquals(paid(PAID_UNTIL), snapshot())

        time = NOW + CatalogBookGate.REFRESH_SECONDS - 1
        gate.foreground()
        assertEquals(1, fake.asked)
        assertEquals(time, snapshot()?.clock)

        time = NOW + CatalogBookGate.REFRESH_SECONDS
        gate.foreground()
        assertEquals(2, fake.asked)

        // Offline the question is not repeated with every return either, and the clock still moves.
        fake.unreachable = IOException("offline")
        time += CatalogBookGate.REFRESH_SECONDS
        gate.foreground()
        gate.foreground()
        assertEquals(3, fake.asked)
        assertEquals(time, snapshot()?.clock)

        // A guest is not asked about.
        fake.signedIn = false
        time += DAY
        gate.foreground()
        assertEquals(3, fake.asked)
    }

    // The reader's route.

    @Test
    fun anOwnBookAndACatalogBookWithPremiumOpenAtOnce() = runBlocking {
        profiles
        first.settings().setPremiumSnapshot(ended(free = listOf("free")))
        for (catalogId in listOf(null, "free")) {
            assertTrue(opening(book(catalogId)).await { it.open }.open)
        }
        // A book that is gone is the reader's to report.
        assertTrue(opening(UUID.randomUUID()).await { it.open }.open)
        first.settings().setPremiumSnapshot(paid(until = NOW + DAY))
        assertTrue(opening(book("lalka")).await { it.open }.open)
        assertEquals(0, fake.asked)
    }

    @Test
    fun aBookAddedWithPremiumStaysClosedUntilPremiumIsBack() = runBlocking {
        profiles
        first.settings().setPremiumSnapshot(ended())
        val store = FakePurchaseStore()
        val model = PremiumModel(store, backend, scope)
        val opening = opening(book("lalka"))
        val closed = opening.await { it.limit != null }
        assertEquals(BookGateState(limit = LibraryLimit.PREMIUM_ENDED), closed)
        assertEquals(1, fake.asked)

        // The purchase on the limits page opens the book that is waiting behind it.
        model.load()
        store.current = listOf(testPurchase("token"))
        model.restoreNow()
        assertEquals(listOf("token"), fake.activated)
        assertEquals(BookGateState(open = true), opening.await { it.open })
        // Open it stays: what happens to Premium later closes the next opening.
        fake.premium = false
        first.settings().setPremiumSnapshot(ended())
        assertEquals(BookGateState(open = true), opening.state.value)
        assertEquals(LibraryLimit.PREMIUM_ENDED, opening(book("lalka")).await { it.limit != null }.limit)
    }

    /** A chapter of a closed book leads to the limits page and leaves the place where the learner stopped. */
    @Test
    fun aChapterMovesThePlaceOnlyInABookThatOpens() = runBlocking {
        profiles
        first.settings().setPremiumSnapshot(ended())
        val books = first.database().learningItems()
        val id = book("lalka")
        val tracks = listOf("one", "two").map {
            LearningTrack(id = it, title = it, mediaFilename = "$it.m4a", duration = 60.0)
        }
        books.upsert(checkNotNull(books.get(id)).copy(tracks = tracks, lastTrackID = "one"))
        val page = BookDetailViewModel(id, ProfileServices(profiles), gate)
        val second = withTimeout(WAIT_MILLIS) { page.state.first { it.chapters.size == 2 } }.chapters.last()

        suspend fun choose() {
            val opened = CompletableDeferred<Unit>()
            withTimeout(WAIT_MILLIS) {
                page.state.first { it.item != null }
                page.openChapter(second) { opened.complete(Unit) }
                opened.await()
            }
        }
        choose()
        assertEquals("one", books.get(id)?.lastTrackID)
        first.settings().setPremiumSnapshot(paid(until = NOW + DAY))
        choose()
        assertEquals("two", books.get(id)?.lastTrackID)
    }

    @Test
    fun aBookThatCannotBeCheckedSaysSoAndOpensWithTheNextAnswer() = runBlocking {
        profiles
        first.settings().setPremiumSnapshot(paid(until = NOW - 30 * DAY, at = NOW - 60 * DAY))
        fake.unreachable = IOException("offline")
        val model = PremiumModel(FakePurchaseStore(), backend, scope)
        val opening = opening(book("lalka"))
        val closed = opening.await { it.limit != null }
        assertEquals(LibraryLimit.PREMIUM_CHECK_NEEDED, closed.limit)

        // The connection is back and Premium turns out to have ended: the page says what to do now.
        fake.unreachable = null
        model.load()
        opening.await { it.limit == LibraryLimit.PREMIUM_ENDED }

        // "Try again" after Premium was renewed elsewhere.
        fake.premium = true
        model.load()
        assertEquals(BookGateState(open = true), opening.await { it.open })
    }

    private companion object {
        const val NOW = 1_800_000_000L
        const val DAY = 24 * 60 * 60L
        const val PAID_UNTIL = 2_000_000_000L
        const val CHECK_MILLIS = 200L
        const val WAIT_MILLIS = 10_000L
    }
}
