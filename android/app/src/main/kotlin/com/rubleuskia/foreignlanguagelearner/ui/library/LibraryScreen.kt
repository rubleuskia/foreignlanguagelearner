package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.book.BookDetailScreen
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.ReadingVocabularyStatus
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.splitsLibrary
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import com.rubleuskia.foreignlanguagelearner.ui.premium.OwnBookEntry
import com.rubleuskia.foreignlanguagelearner.ui.premium.rememberOwnBookEntry

/**
 * The Library tab: the empty state of `ContentView.library` or the shelf. When [splitsLibrary] allows it, the
 * shelf and the book page share the screen, as the iPad split: a tap on a book fills the right column instead of
 * pushing a page, and the most recent book is open there to begin with.
 */
@Composable
fun LibraryScreen(navController: NavController, viewModel: LibraryViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val ownBooks = rememberOwnBookEntry(navController)
    BoxWithConstraints(Modifier.fillMaxSize().testTag("library.screen")) {
        val wide = splitsLibrary(maxWidth, maxHeight)
        Column(Modifier.fillMaxSize()) {
            ReadingVocabularyStatus(state.vocabulary, onRetry = viewModel::retryVocabulary)
            when {
                !state.loaded -> Box(Modifier.fillMaxSize())
                state.isEmpty -> EmptyLibrary(
                    onOpenLibrary = { navController.openPage(Route.BuiltinLibrary(featured = true)) },
                    onAddBook = { ownBooks.open(Route.ImportWizard()) },
                )
                wide -> TwoColumnLibrary(state, viewModel, navController, ownBooks)
                else -> Shelf(state, viewModel, navController, ownBooks) {
                    navController.openPage(Route.BookDetail(it.id.toString()))
                }
            }
        }
    }
    MessageAlert(stringResource(R.string.library), localizedMessage(state.error), onDismiss = viewModel::clearError)
}

@Composable
private fun Shelf(
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    navController: NavController,
    ownBooks: OwnBookEntry,
    onOpenBook: (LearningItemEntity) -> Unit,
) {
    LibraryShelf(
        state = state,
        viewModel = viewModel,
        onOpenBook = onOpenBook,
        onResume = { navController.openPage(Route.reader(it)) },
        onUpdate = { item, action ->
            ownBooks.open(Route.ImportWizard(itemID = item.id.toString(), action = action.raw))
        },
        onFiles = { navController.openPage(Route.BookFiles(it.id.toString())) },
    )
}

@Composable
private fun TwoColumnLibrary(
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    navController: NavController,
    ownBooks: OwnBookEntry,
) {
    var selectedID by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = selectedID?.takeIf { id -> state.items.any { it.id.toString() == id } }
        ?: (state.recent ?: state.filtered.firstOrNull())?.id?.toString()
    Row(Modifier.fillMaxSize().testTag("library.two-column")) {
        Box(Modifier.weight(SHELF_WEIGHT).fillMaxSize()) {
            Shelf(state, viewModel, navController, ownBooks) { selectedID = it.id.toString() }
        }
        VerticalDivider()
        Box(Modifier.weight(DETAIL_WEIGHT).fillMaxSize().testTag("library.detail-pane")) {
            if (shown != null) {
                BookDetailScreen(navController, shown, onMissing = { selectedID = null })
            }
        }
    }
}

private const val SHELF_WEIGHT = 0.42f
private const val DETAIL_WEIGHT = 0.58f

@Composable
private fun EmptyLibrary(onOpenLibrary: () -> Unit, onAddBook: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        androidx.compose.material3.Icon(
            Icons.Filled.LibraryBooks,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 16.dp),
        )
        Text(
            stringResource(R.string.your_library_is_empty),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.start_with_alice_in_wonderland_open_the_library_download),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
        )
        Button(onClick = onOpenLibrary, modifier = Modifier.fillMaxWidth().testTag("library.start-tutorial")) {
            androidx.compose.material3.Icon(Icons.Filled.LibraryBooks, contentDescription = null)
            Text(stringResource(R.string.open_the_library), Modifier.padding(start = 8.dp))
        }
        OutlinedButton(
            onClick = onAddBook,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("library.upload"),
        ) {
            androidx.compose.material3.Icon(Icons.Filled.Add, contentDescription = null)
            Text(stringResource(R.string.add_your_own_book), Modifier.padding(start = 8.dp))
        }
    }
}
