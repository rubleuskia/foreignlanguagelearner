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
import com.rubleuskia.foreignlanguagelearner.ui.common.WIDE_LAYOUT_MIN_WIDTH
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage

/**
 * The Library tab: the empty state of `ContentView.library` or the shelf. From [WIDE_LAYOUT_MIN_WIDTH] the shelf
 * and the book page share the screen, as the iPad split: a tap on a book fills the right column instead of
 * pushing a page, and the most recent book is open there to begin with.
 */
@Composable
fun LibraryScreen(navController: NavController, viewModel: LibraryViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().testTag("library.screen")) {
        ReadingVocabularyStatus(state.vocabulary, onRetry = viewModel::retryVocabulary)
        when {
            !state.loaded -> Box(Modifier.fillMaxSize())
            state.isEmpty -> EmptyLibrary(
                onOpenLibrary = { navController.navigate(Route.BuiltinLibrary(featured = true)) },
                onAddBook = { navController.navigate(Route.ImportWizard()) },
            )
            else -> LibraryShelf(
                state = state,
                viewModel = viewModel,
                onOpenBook = { navController.navigate(Route.BookDetail(it.id.toString())) },
                onResume = { navController.navigate(Route.reader(it)) },
                onUpdate = { item, action ->
                    navController.navigate(Route.ImportWizard(itemID = item.id.toString(), action = action.raw))
                },
                onFiles = { navController.navigate(Route.BookFiles(it.id.toString())) },
            )
    BoxWithConstraints(Modifier.fillMaxSize().testTag("library.screen")) {
        val wide = maxWidth >= WIDE_LAYOUT_MIN_WIDTH
        Column(Modifier.fillMaxSize()) {
            ReadingVocabularyStatus(state.vocabulary, onRetry = viewModel::retryVocabulary)
            when {
                !state.loaded -> Box(Modifier.fillMaxSize())
                state.isEmpty -> EmptyLibrary(
                    onOpenLibrary = { navController.navigate(Route.BuiltinLibrary(featured = true)) },
                    onAddBook = { navController.navigate(Route.ImportWizard()) },
                )
                wide -> TwoColumnLibrary(state, viewModel, navController)
                else -> Shelf(state, viewModel, navController) {
                    navController.navigate(Route.BookDetail(it.id.toString()))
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
    onOpenBook: (LearningItemEntity) -> Unit,
) {
    LibraryShelf(
        state = state,
        viewModel = viewModel,
        onOpenBook = onOpenBook,
        onResume = { navController.navigate(Route.Reader(it.id.toString())) },
        onUpdate = { item, action ->
            navController.navigate(Route.ImportWizard(itemID = item.id.toString(), action = action.raw))
        },
        onFiles = { navController.navigate(Route.BookFiles(it.id.toString())) },
    )
}

@Composable
private fun TwoColumnLibrary(state: LibraryUiState, viewModel: LibraryViewModel, navController: NavController) {
    var selectedID by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = selectedID?.takeIf { id -> state.items.any { it.id.toString() == id } }
        ?: (state.recent ?: state.filtered.firstOrNull())?.id?.toString()
    Row(Modifier.fillMaxSize().testTag("library.two-column")) {
        Box(Modifier.weight(SHELF_WEIGHT).fillMaxSize()) {
            Shelf(state, viewModel, navController) { selectedID = it.id.toString() }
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
            stringResource(R.string.start_with_the_little_prince_open_the_library_download_ma_y),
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
