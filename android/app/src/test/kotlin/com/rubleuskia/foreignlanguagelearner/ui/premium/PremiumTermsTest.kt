package com.rubleuskia.foreignlanguagelearner.ui.premium

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentState
import com.rubleuskia.foreignlanguagelearner.cloud.CloudStorageState
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.premium.ModelRequests
import com.rubleuskia.foreignlanguagelearner.core.premium.PlanLimits
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryAllowance
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPeriod
import com.rubleuskia.foreignlanguagelearner.premium.PremiumPlan
import com.rubleuskia.foreignlanguagelearner.premium.PremiumState
import com.rubleuskia.foreignlanguagelearner.premium.PremiumTerms
import com.rubleuskia.foreignlanguagelearner.premium.TEST_ACCOUNT
import com.rubleuskia.foreignlanguagelearner.premium.TEST_PRODUCT
import com.rubleuskia.foreignlanguagelearner.premium.testUsage
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountUiState
import com.rubleuskia.foreignlanguagelearner.ui.cloud.AlignmentError
import com.rubleuskia.foreignlanguagelearner.ui.cloud.CloudStorageContent
import com.rubleuskia.foreignlanguagelearner.ui.reader.AutoTranslationStatus
import com.rubleuskia.foreignlanguagelearner.ui.reader.AutoTranslationUiState
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import com.rubleuskia.foreignlanguagelearner.ui.translation.TranslationHelpContent
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Premium rules of 2026-12-29 on the screens: every number of the plans is the server's, what is used is shown,
 * Premium is offered only while it is sold to the account, and a full cloud storage leads to the books in the cloud.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class PremiumTermsTest {
    @get:Rule val compose = createComposeRule()

    private val events = ArrayList<String>()

    /** Numbers no text of the app has, so that a number on screen can only be the server's. */
    private val limits = PlanLimits(
        trialRequests = 150,
        premiumRequests = 7000,
        questionsPerDay = 40,
        pageSentencesPerRequest = 4,
        alignmentHours = 25,
        alignmentsPerDay = 12,
        storageGigabytes = 15,
        downloadGigabytesPerDay = 6,
    )
    private val plans = listOf(
        PremiumPlan(TEST_PRODUCT, "yearly", PremiumPeriod.YEAR, "$39.99", "$3.33"),
        PremiumPlan(TEST_PRODUCT, "monthly", PremiumPeriod.MONTH, "$5.99"),
    )
    private val actions = PremiumActions(
        buy = { events += "buy ${it.offerToken}" },
        reload = {},
        restore = {},
        retry = {},
        manage = {},
        manageStorage = { events += "storage" },
    )

    @Before
    fun reset() {
        PremiumOffer.shown = true
    }

    private fun allowance(premium: Boolean, onSale: Boolean = true, limits: PlanLimits? = this.limits) = LibraryAllowance(
        premium = premium,
        premiumExpiresAt = if (premium) 2_000_000_000 else null,
        freeCatalogBooks = emptyList(),
        modelRequests = if (premium) ModelRequests(7000, 40, 6960) else ModelRequests(150, 12, 138),
        limits = limits,
        purchases = if (onSale) LibraryAllowance.Offer(TEST_ACCOUNT, listOf(TEST_PRODUCT)) else null,
    )

    private fun show(terms: PremiumTerms = PremiumTerms(), content: @Composable () -> Unit) = compose.setContent {
        ForeignLanguageLearnerTheme(darkTheme = false) {
            CompositionLocalProvider(LocalPremiumTerms provides terms, content = content)
        }
    }

    private fun showPage(state: PremiumState, terms: PremiumTerms = PremiumTerms()) =
        show(terms) { PremiumContent(state, limit = null, actions) }

    private fun text(value: String) = compose.onNodeWithText(value)

    // The Premium page

    @Test
    fun aFreeAccountSeesItsRequestsThePlansInTheServersNumbersAndWhatABuyerIsTold() {
        showPage(
            PremiumState(signedIn = true, allowance = allowance(premium = false), plans = plans, usage = testUsage),
        )
        compose.onNodeWithTag("premium.requests").assertTextEquals("Free requests: 12 of 150")
        text("The whole catalog, any number of own books and 25 hours of audio synchronization a month.").assertExists()
        text("7000 contextual translations, explanations and questions a month.").assertExists()
        text("Up to 15 GB of your own books in the cloud.").assertExists()
        text("150 contextual translations, explanations and questions, for all time.").assertExists()
        // Before the purchase buttons.
        text("Catalog books open while Premium is active. Your own books stay open after it ends.").assertExists()
        text("Up to 40 questions a day and 6 GB of downloads a day.").assertExists()
        text("A page of parallel text uses one request for every 4 sentences.").assertExists()
        val disclosures = compose.onNodeWithTag("premium.disclosures").fetchSemanticsNode()
        val buy = compose.onNodeWithTag("premium.buy.yearly").fetchSemanticsNode()
        assertEquals(
            "The disclosures stand above the purchase",
            true,
            disclosures.positionInRoot.y + disclosures.size.height <= buy.positionInRoot.y,
        )
        compose.onNodeWithTag("premium.buy.monthly").performScrollTo().performClick()
        assertEquals(listOf("buy monthly"), events)
        // The hours belong to Premium; the storage line is for books that are still in the cloud.
        compose.onNodeWithTag("premium.hours").assertDoesNotExist()
        compose.onNodeWithTag("premium.storage").assertTextEquals("Your books in the cloud: 3.4 GB of 10 GB")
        compose.onNodeWithTag("premium.storage.manage").performScrollTo().performClick()
        assertEquals(listOf("buy monthly", "storage"), events)
    }

    @Test
    fun aFreeAccountWithNothingInTheCloudHasNoStorageLine() {
        val empty = testUsage.copy(storageBytes = CloudAlignmentUsage.Used(10_000_000_000, 0))
        showPage(PremiumState(signedIn = true, allowance = allowance(premium = false), plans = plans, usage = empty))
        compose.onNodeWithTag("premium.requests").assertExists()
        compose.onNodeWithTag("premium.storage").assertDoesNotExist()
        compose.onNodeWithTag("premium.storage.manage").assertDoesNotExist()
    }

    @Test
    fun withPremiumTheRequestsTheHoursAndTheStorageAreShown() {
        showPage(PremiumState(signedIn = true, allowance = allowance(premium = true), usage = testUsage))
        compose.onNodeWithTag("premium.active").assertExists()
        compose.onNodeWithTag("premium.requests").assertTextEquals("Requests this month: 40 of 7000")
        compose.onNodeWithTag("premium.hours").assertTextEquals("Synchronization hours this month: 7.5 of 20")
        compose.onNodeWithTag("premium.storage").assertTextEquals("Your books in the cloud: 3.4 GB of 10 GB")
        compose.onNodeWithTag("premium.storage.manage").performClick()
        assertEquals(listOf("storage"), events)
        compose.onNodeWithTag("premium.buy.yearly").assertDoesNotExist()
    }

    /** The usage route may fail: the page stands without those lines, and the storage can still be managed. */
    @Test
    fun withPremiumAndNoAnswerAboutTheUsageTheStorageCanStillBeManaged() {
        showPage(PremiumState(signedIn = true, allowance = allowance(premium = true)))
        compose.onNodeWithTag("premium.requests").assertExists()
        compose.onNodeWithTag("premium.hours").assertDoesNotExist()
        compose.onNodeWithTag("premium.storage").assertDoesNotExist()
        compose.onNodeWithTag("premium.storage.manage").assertExists()
    }

    /** `library.google_purchases` is absent: nothing is offered for sale, whatever the store would sell. */
    @Test
    fun nothingIsOfferedWhilePremiumIsNotOnSale() {
        showPage(PremiumState(signedIn = true, allowance = allowance(premium = false, onSale = false), plans = plans))
        compose.onNodeWithTag("premium.buy.yearly").assertDoesNotExist()
        compose.onNodeWithTag("premium.buy.monthly").assertDoesNotExist()
        compose.onNodeWithTag("premium.restore").assertDoesNotExist()
        text("Premium is not on sale yet.").assertExists()
    }

    /** A guest and an account that was never online: the plans are described without a number of the app's own. */
    @Test
    fun withoutTheServersNumbersThePageHasNone() {
        showPage(PremiumState(signedIn = false))
        text("The whole catalog and your own books").assertExists()
        text("Catalog books open while Premium is active. Your own books stay open after it ends.").assertExists()
        compose.onNodeWithTag("premium.disclosures").assertDoesNotExist()
        val shown = compose.onNodeWithTag("premium.screen").fetchSemanticsNode().children
            .flatMap { it.config.getOrElse(SemanticsProperties.Text) { emptyList() } }
            .joinToString(" ") { it.text }
        assertEquals(true, shown.contains("The whole catalog and your own books"))
        assertEquals("No number on the page: $shown", false, shown.any(Char::isDigit))
    }

    /** Offline the page has what the device kept of the last answer. */
    @Test
    fun theNumbersKeptOnTheDeviceAreShownBeforeTheBackendAnswers() {
        showPage(PremiumState(signedIn = true, loading = true), PremiumTerms(limits = limits))
        text("7000 contextual translations, explanations and questions a month.").assertExists()
        text("150 contextual translations, explanations and questions, for all time.").assertExists()
    }

    // The reader's line when the requests ran out

    private fun strip(error: ContextAnalysisError?, onSale: Boolean, message: String? = null) = show(
        PremiumTerms(onSale = onSale),
    ) {
        AutoTranslationStatus(
            AutoTranslationUiState(
                enabled = true,
                limit = error,
                errorMessage = message?.let { LocalizableMessage(it) },
            ),
            onRetry = { events += "retry" },
        )
    }

    @Test
    fun theUsedUpFreeRequestsAreSaidWithGetPremiumAndWithoutRetry() {
        strip(ContextAnalysisError.TRIAL_EXHAUSTED, onSale = true)
        compose.onNodeWithTag("reader.auto-translation.limit")
            .assertTextEquals("You have used all free contextual translation requests.")
        compose.onNodeWithTag("reader.auto-translation.premium").assertExists()
        compose.onNodeWithTag("reader.retry-auto-translation").assertDoesNotExist()
        // The book did not open the Premium page by itself.
        compose.onNodeWithTag("premium.screen").assertDoesNotExist()
    }

    @Test
    fun theUsedUpFreeRequestsAreOnlySaidWhilePremiumIsNotOnSale() {
        strip(ContextAnalysisError.TRIAL_EXHAUSTED, onSale = false)
        compose.onNodeWithTag("reader.auto-translation.limit").assertExists()
        compose.onNodeWithTag("reader.auto-translation.premium").assertDoesNotExist()
        compose.onNodeWithTag("reader.retry-auto-translation").assertDoesNotExist()
    }

    @Test
    fun theMonthAndTheDayOfPremiumAreSaidAsPlainText() {
        strip(ContextAnalysisError.DAILY_ATTEMPTS_REACHED, onSale = true)
        compose.onNodeWithTag(
            "reader.auto-translation.limit",
        ).assertTextEquals("Too many requests today. Try again tomorrow.")
        compose.onNodeWithTag("reader.auto-translation.premium").assertDoesNotExist()
        compose.onNodeWithTag("reader.retry-auto-translation").assertDoesNotExist()
    }

    @Test
    fun anotherFailureKeepsItsRetry() {
        strip(null, onSale = true, message = ContextAnalysisError.NETWORK_UNAVAILABLE.userMessage)
        compose.onNodeWithTag("reader.auto-translation.limit").assertDoesNotExist()
        compose.onNodeWithTag("reader.retry-auto-translation").performClick()
        assertEquals(listOf("retry"), events)
    }

    // Books in the cloud

    private fun stored(id: String, title: String, bytes: Long?) =
        CloudAlignmentJob(
            jobId = id,
            title = title,
            language = "pl",
            status = "succeeded",
            progress = 100,
            storedBytes = bytes,
        )

    @Test
    fun aBookIsDeletedFromTheCloudOnlyAfterTheQuestion() {
        val state = CloudStorageState(
            books = listOf(stored("large", "Lalka", 2_500_000_000), stored("small", "Antek", 40_000_000)),
            usage = CloudAlignmentUsage.Used(10_000_000_000, 2_540_000_000),
            loaded = true,
        )
        show { CloudStorageContent(state, onDelete = { events += "delete $it" }) }
        compose.onNodeWithTag("storage.usage").assertTextEquals("Your books in the cloud: 2.5 GB of 10 GB")
        text("Lalka").assertExists()
        text("40 MB").assertExists()
        compose.onNodeWithTag("storage.delete.large").performClick()
        text("Delete this book from the cloud?").assertExists()
        text(
            "The book stays on this device. It can no longer be downloaded to another device, " +
                "and the hours used for it are not returned.",
        ).assertExists()
        assertEquals(emptyList<String>(), events)
        text("Cancel").performClick()
        assertEquals(emptyList<String>(), events)
        compose.onNodeWithTag("storage.delete.small").performClick()
        compose.onNodeWithTag("storage.confirm").performClick()
        assertEquals(listOf("delete small"), events)
    }

    @Test
    fun aRefusedDeletionIsSaidOnThePage() {
        val state = CloudStorageState(
            books = listOf(stored("busy", "Lalka", 1_000)),
            loaded = true,
            error = LocalizableMessage("A book that is being synchronized cannot be deleted yet."),
        )
        show { CloudStorageContent(state, onDelete = {}) }
        compose.onNodeWithTag(
            "storage.error",
        ).assertTextEquals("A book that is being synchronized cannot be deleted yet.")
    }

    @Test
    fun aFullStorageOffersTheBooksInTheCloud() {
        val full = CloudAlignmentState(
            error = LocalizableMessage("Your cloud storage is full. Delete a book from the cloud to upload a new one."),
            storageFull = true,
        )
        show { AlignmentError(full, onRefresh = {}, onManageStorage = { events += "storage" }) }
        compose.onNodeWithTag("alignment.error")
            .assertTextEquals("Your cloud storage is full. Delete a book from the cloud to upload a new one.")
        compose.onNodeWithTag("alignment.storage").performClick()
        assertEquals(listOf("storage"), events)
    }

    // "How to get translations"

    private fun help(terms: PremiumTerms) = show(terms) {
        TranslationHelpContent(
            account = AccountUiState(profile = AccountProfile.guest),
            cloudAnalysisEnabled = false,
            onToggleCloudAnalysis = {},
            accountSection = { Text("Account section") },
        )
    }

    @Test
    fun theHelpNamesTheFreeRequestsInTheServersNumber() {
        help(PremiumTerms(limits = limits))
        text("Contextual translation with notes on grammar and word use.").assertExists()
        compose.onNodeWithTag("translation-help.free-requests").assertTextEquals("The first 150 requests are free.")
    }

    @Test
    fun theHelpOfAGuestNamesNoNumber() {
        help(PremiumTerms())
        text("Contextual translation with notes on grammar and word use.").assertExists()
        compose.onNodeWithTag("translation-help.free-requests").assertDoesNotExist()
    }
}
