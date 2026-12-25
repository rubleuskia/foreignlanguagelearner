package com.rubleuskia.foreignlanguagelearner.ui.builtin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.catalog.BookActivity
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.BookCoverImage
import com.rubleuskia.foreignlanguagelearner.ui.common.BookCreditsView
import com.rubleuskia.foreignlanguagelearner.ui.common.DisclosureHeader
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.SourceDisclosure
import com.rubleuskia.foreignlanguagelearner.ui.common.languageName
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.openPage

/** "Built-in library": the free catalog with download, progress and "Open book" (`BuiltinLibraryView`). */
@Composable
fun BuiltinLibraryScreen(navController: NavController, viewModel: BuiltinLibraryViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        viewModel.imported.flowWithLifecycle(lifecycle).collect {
            navController.navigate(Route.Reader(it.id.toString()))
        }
    }
    Column(Modifier.fillMaxSize().testTag("builtin.screen")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
            IconButton(
                onClick = viewModel::refresh,
                enabled = !state.loading,
                modifier = Modifier.testTag("builtin.refresh"),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
            }
        }
        when {
            state.loading && state.books.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.loading_catalog), Modifier.padding(top = 12.dp))
                }
            }
            state.books.isEmpty() -> Text(
                stringResource(R.string.no_books_available_please_try_again_later),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp),
            ) {
                items(state.books, key = { it.id }) { book ->
                    BookRow(
                        book = book,
                        state = state,
                        featured = viewModel.featured && book.id == BuiltinLibraryViewModel.TOUR_BOOK_ID,
                        onOpen = { navController.openPage(Route.BookDetail(it.id.toString())) },
                        onDownload = { viewModel.download(book) },
                        onCancel = viewModel::cancelDownload,
                    )
                    HorizontalDivider(
                        Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
            }
        }
    }
    MessageAlert(
        stringResource(R.string.built_in_library),
        localizedMessage(state.error),
        onDismiss = viewModel::clearError,
    )
}

@Composable
@Suppress("LongParameterList")
private fun BookRow(
    book: LibraryBook,
    state: BuiltinLibraryUiState,
    featured: Boolean,
    onOpen: (com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity) -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val metadata = book.metadata
    val existing = state.existing(book)
    Column(
        Modifier.fillMaxWidth().padding(16.dp).testTag("builtin.book.${book.id}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (featured) {
            Text(
                stringResource(R.string.start_here_a_guided_tour_of_every_button),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("builtin.featured"),
            )
        }
        Row(verticalAlignment = Alignment.Top) {
            BookCoverImage(
                Modifier.size(64.dp, 88.dp).clip(RoundedCornerShape(6.dp)),
                bundledName = metadata.coverName ?: "cover-books",
            )
            Column(Modifier.padding(start = 14.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(book.title, style = MaterialTheme.typography.titleMedium)
                metadata.author?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                val parts = mutableListOf(languageName(book.language))
                metadata.chapterCount?.let { parts += pluralStringResource(R.plurals.d_chapters, it, it) }
                parts += Formatting.bytes(context, book.bytes)
                Text(
                    parts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        AuthorInfo(book)
        metadata.credits?.let { SourceDisclosure { BookCreditsView(it) } }
        when {
            existing != null -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.already_in_library),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = { onOpen(existing) }, modifier = Modifier.testTag("builtin.open.${book.id}")) {
                    Text(stringResource(R.string.open_book))
                }
            }
            state.download.selected == book.id -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val downloading = state.download.activity == BookActivity.DOWNLOADING
                Text(
                    stringResource(if (downloading) R.string.downloading_and_verifying else R.string.adding_to_library),
                    style = MaterialTheme.typography.bodySmall,
                )
                val progress = state.download.progress
                if (progress != null) {
                    LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (downloading) {
                    TextButton(onClick = onCancel, modifier = Modifier.testTag("builtin.cancel.${book.id}")) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
            else -> Button(
                onClick = onDownload,
                enabled = state.download.selected == null,
                modifier = Modifier.testTag("builtin.download.${book.id}"),
            ) { Text(stringResource(R.string.download)) }
        }
    }
}

@Composable
internal fun AuthorInfo(book: LibraryBook) {
    val biography = book.metadata.biography(LocalConfiguration.current.locales[0].language) ?: return
    var expanded by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    Column {
        DisclosureHeader(
            stringResource(R.string.about_the_author),
            expanded,
            MaterialTheme.typography.labelLarge,
            onToggle = { expanded = !expanded },
        )
        if (expanded) {
            Text(biography, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            book.metadata.sourceURL?.let { url ->
                TextButton(onClick = { uriHandler.openUri(url) }) { Text(stringResource(R.string.source)) }
            }
        }
    }
}
