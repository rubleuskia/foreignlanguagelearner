package com.rubleuskia.foreignlanguagelearner.ui.catalog

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogState
import com.rubleuskia.foreignlanguagelearner.catalog.PendingImport
import com.rubleuskia.foreignlanguagelearner.catalog.alignmentJob
import com.rubleuskia.foreignlanguagelearner.catalog.catalogBook
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.ui.common.KEYBOARD_HEIGHT
import com.rubleuskia.foreignlanguagelearner.ui.common.OpenKeyboard
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The catalog tab rendered for a signed-in account and for a guest. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class CatalogScreenTest {
    @get:Rule val compose = createComposeRule()

    private val ready = CatalogBook.ready(
        LibraryBook("maly-ksiaze", "Mały Książę", "pl", 1, "a", author = "Saint-Exupéry"),
    )
    private val opened = ArrayList<String>()
    private val genres = ArrayList<String>()
    private val searches = ArrayList<String>()
    private var requests = 0
    private val loadingIndicator = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
    private val actions = CatalogActions(
        reload = {},
        setSearch = { searches += it },
        setGenre = {},
        openBook = { opened += it },
        openGenre = { genres += it },
        openRequests = { requests += 1 },
        addOwnBook = {},
    )

    private fun render(state: CatalogUiState) {
        compose.setContent { ForeignLanguageLearnerTheme(darkTheme = false) { CatalogContent(state, actions) } }
    }

    /** The list knew nothing of the keyboard: the last books found stayed under it however far one scrolled. */
    @Test fun theLastBookFoundScrollsAboveTheKeyboard() {
        val books = (1..FOUND).map { catalogBook("lalka-$it").copy(title = "Lalka $it", author = "Prus") }
        val state = CatalogUiState(catalog = CatalogState(books = books, hasCatalogAccess = true), search = "lalka")
        compose.setContent {
            OpenKeyboard {
                ForeignLanguageLearnerTheme(darkTheme = false) { CatalogContent(state, actions) }
            }
        }
        val list = compose.onNodeWithTag("catalog.list")
        list.performTouchInput { repeat(FOUND) { swipeUp() } }
        val last = compose.onNodeWithTag("catalog.book.lalka-$FOUND").getUnclippedBoundsInRoot().bottom
        val keyboard = list.getUnclippedBoundsInRoot().bottom - KEYBOARD_HEIGHT
        assertTrue("The last book ends at $last, the keyboard begins at $keyboard", last <= keyboard)
    }

    @Test fun signedInAccountSeesTheShelvesTheRequestsLinkAndOpensBooks() {
        val lalka = catalogBook("lalka").copy(title = "Lalka", author = "Prus")
        val state = CatalogUiState(
            catalog = CatalogState(
                books = listOf(
                    ready,
                    lalka,
                    catalogBook("ballady", shelves = listOf("poetry")).copy(title = "Ballady"),
                ),
                pending = mapOf("lalka" to PendingImport(lalka, alignmentJob("job-lalka", "aligning", 40))),
                hasCatalogAccess = true,
            ),
        )
        render(state)
        val list = compose.onNodeWithTag("catalog.list")
        compose.onNodeWithTag("catalog.free-shelf").assertDoesNotExist()
        compose.onNodeWithTag("catalog.genres").assertExists()
        compose.onNodeWithTag("catalog.requests").performClick()
        assertEquals(1, requests)
        compose.onNodeWithTag("catalog.search").performTextInput("Bal")
        assertEquals(listOf("Bal"), searches)
        list.performScrollToNode(hasTestTag("catalog.shelf.ready"))
        compose.onNodeWithTag("catalog.shelf.ready").assertExists()
        compose.onNodeWithText("Mały Książę").assertExists()
        list.performScrollToNode(hasTestTag("catalog.shelf.novels"))
        compose.onNodeWithText("Prus").assertExists()
        compose.onNodeWithTag("catalog.book.lalka").performClick()
        assertEquals(listOf("lalka"), opened)
        compose.onNodeWithTag("catalog.shelf.novels").onChildren().filterToOne(hasText("Novels")).performClick()
        assertEquals(listOf("novels"), genres)
        list.performScrollToNode(hasTestTag("catalog.shelf.poetry"))
        compose.onNodeWithText("Ballady").assertExists()
    }

    @Test fun searchShowsAGridAndAnEmptyResultShowsAHint() {
        render(CatalogUiState(catalog = CatalogState(books = listOf(ready), hasCatalogAccess = true), search = "zzz"))
        compose.onNodeWithTag("catalog.shelf.ready").assertDoesNotExist()
        compose.onNodeWithTag("catalog.empty").assertExists()
        compose.onNodeWithText("Try another search.").assertExists()
    }

    @Test fun aFailedCatalogDoesNotClaimThatNothingWasFound() {
        render(
            CatalogUiState(
                catalog = CatalogState(error = LocalizableMessage("No connection."), hasCatalogAccess = true),
            ),
        )
        compose.onNodeWithTag("catalog.error").assertExists()
        compose.onNodeWithTag("catalog.empty").assertDoesNotExist()
    }

    @Test fun freeBooksThatDidNotLoadDoNotClaimThatNothingWasFound() {
        render(CatalogUiState(catalog = CatalogState(legacyError = LocalizableMessage("No connection."))))
        compose.onNodeWithText("No connection.").assertExists()
        compose.onNodeWithTag("catalog.empty").assertDoesNotExist()
    }

    @Test fun theFirstLoadHasOneSignOfLoading() {
        render(CatalogUiState(catalog = CatalogState(loading = true)))
        compose.onNodeWithText("Loading catalog…").assertExists()
        compose.onNode(loadingIndicator).assertExists()
    }

    @Test fun aRefreshHasOneSignOfLoadingAndLeavesTheListInPlace() {
        render(CatalogUiState(catalog = CatalogState(books = listOf(ready), loading = true)))
        compose.onNodeWithText("Loading catalog…").assertDoesNotExist()
        compose.onNode(loadingIndicator).assertExists()
    }

    @Test fun guestSeesTheFreeShelfOnly() {
        render(CatalogUiState(catalog = CatalogState(books = listOf(ready), hasCatalogAccess = false)))
        compose.onNodeWithTag("catalog.free-shelf").assertExists()
        compose.onNodeWithTag("catalog.sign-in-hint").assertExists()
        compose.onNodeWithText("Free books").assertExists()
        compose.onNodeWithTag("catalog.add-own-book").assertExists()
        compose.onNodeWithTag("catalog.genres").assertDoesNotExist()
        compose.onNodeWithTag("catalog.shelf.ready").assertDoesNotExist()
        compose.onNodeWithText("Mały Książę").assertExists()
    }
}

private const val FOUND = 12
