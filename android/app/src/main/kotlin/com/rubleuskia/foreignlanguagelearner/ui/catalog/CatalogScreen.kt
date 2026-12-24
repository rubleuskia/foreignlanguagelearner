package com.rubleuskia.foreignlanguagelearner.ui.catalog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.cloud.alignmentStatusLine
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage

/** The Catalog tab (`CatalogView`): shelves, genres and search for every signed-in account, the free shelf for guests. */
@Composable
fun CatalogScreen(navController: NavController, viewModel: CatalogViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    CatalogContent(
        state,
        CatalogActions(
            reload = viewModel::reload,
            setSearch = viewModel::setSearch,
            setGenre = viewModel::setGenre,
            openBook = { navController.navigate(Route.CatalogBook(it)) },
            openGenre = { navController.navigate(Route.CatalogGenre(it)) },
            openRequests = { navController.navigate(Route.CatalogRequests) },
            addOwnBook = { navController.navigate(Route.ImportWizard()) },
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogContent(state: CatalogUiState, actions: CatalogActions) {
    val catalog = state.catalog
    val filtered = state.filtered
    // One sign of loading: the line in the empty list, or the pull indicator over the books already there.
    val firstLoad = catalog.loading && catalog.books.isEmpty()
    // Without a list the empty result says nothing about the search: the error above explains it.
    val answered = catalog.error == null && (catalog.legacyError == null || catalog.books.isNotEmpty())
    PullToRefreshBox(
        isRefreshing = catalog.loading && !firstLoad,
        onRefresh = actions.reload,
        modifier = Modifier.fillMaxSize().testTag("catalog.screen"),
    ) {
        LazyColumn(
            Modifier.fillMaxSize().testTag("catalog.list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = state.search,
                        onValueChange = actions.setSearch,
                        placeholder = { Text(stringResource(R.string.search_by_title_or_author)) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("catalog.search"),
                    )
                    IconButton(
                        onClick = actions.reload,
                        enabled = !catalog.loading,
                        modifier = Modifier.testTag("catalog.refresh"),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
                    }
                }
            }
            if (firstLoad) {
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.padding(end = 12.dp))
                        Text(stringResource(R.string.loading_catalog))
                    }
                }
            }
            catalog.error?.let { error ->
                item {
                    Column {
                        Text(
                            localizedMessage(error).orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("catalog.error"),
                        )
                        TextButton(onClick = actions.reload) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
            catalog.legacyError?.let { error ->
                item {
                    Text(
                        localizedMessage(error).orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (catalog.pending.isNotEmpty()) {
                item {
                    Row(
                        Modifier.fillMaxWidth().clickable(
                            onClick = actions.openRequests,
                        ).padding(vertical = 8.dp).testTag("catalog.requests"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            stringResource(R.string.import_requests),
                            Modifier.padding(start = 12.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            if (catalog.hasCatalogAccess) {
                item { GenreChips(state.genre, actions.setGenre) }
            }
            when {
                !catalog.hasCatalogAccess -> item { FreeShelf(filtered, actions) }
                state.search.isNotBlank() -> item { CatalogGrid(filtered, actions.openBook) }
                else -> items(CatalogShelf.entries.filter { state.shelf(it).isNotEmpty() }, key = { it.id }) { shelf ->
                    ShelfRow(shelf, state.shelf(shelf), actions)
                }
            }
            if (!catalog.loading && answered && filtered.isEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("catalog.empty"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(stringResource(R.string.no_books_found), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.try_another_search),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GenreChips(selected: String?, onSelect: (String?) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("catalog.genres")) {
        item {
            FilterChip(selected = selected == null, onClick = {
                onSelect(null)
            }, label = { Text(stringResource(R.string.all_genres)) })
        }
        items(CatalogShelf.entries, key = { it.id }) { shelf ->
            FilterChip(
                selected = selected == shelf.id,
                onClick = { onSelect(shelf.id) },
                label = { Text(stringResource(shelf.title)) },
                modifier = Modifier.testTag("catalog.genre.${shelf.id}"),
            )
        }
    }
}

/** Guests: the free shelf, no catalog genres or errors. */
@Composable
private fun FreeShelf(books: List<CatalogBook>, actions: CatalogActions) {
    Column(Modifier.fillMaxWidth().testTag("catalog.free-shelf"), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            stringResource(R.string.free_books),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Text(
            stringResource(R.string.every_book_here_comes_with_audio_and_synchronized_text_more),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.sign_in_with_google_in_settings_to_open_the_whole_catalog_3),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("catalog.sign-in-hint"),
        )
        CatalogGrid(books, actions.openBook)
        OutlinedButton(onClick = actions.addOwnBook, modifier = Modifier.testTag("catalog.add-own-book")) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text(stringResource(R.string.add_your_own_book), Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun ShelfRow(shelf: CatalogShelf, books: List<CatalogBook>, actions: CatalogActions) {
    Column(
        Modifier.fillMaxWidth().testTag("catalog.shelf.${shelf.id}"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { actions.openGenre(shelf.id) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(shelf.title),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(books.take(SHELF_PREVIEW), key = { it.id }) { book ->
                CatalogCard(book, Modifier.width(148.dp).clickable { actions.openBook(book.id) })
            }
        }
    }
}

/** The cover, title, author and duration of a book (`CatalogCard`). */
@Composable
fun CatalogCard(book: CatalogBook, modifier: Modifier = Modifier) {
    Column(modifier.testTag("catalog.book.${book.id}"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CatalogCover(book, Modifier.fillMaxWidth().height(188.dp).clip(RoundedCornerShape(8.dp)))
        Text(book.title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
        Text(
            book.author,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        if (book.duration.isNotEmpty()) {
            Text(
                book.duration,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** An adaptive grid of cards; sized to its content so it nests in the tab's list. */
@Composable
fun CatalogGrid(books: List<CatalogBook>, onOpen: (String) -> Unit) {
    val columns = 2
    val rows = books.chunked(columns)
    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        for (row in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (book in row) {
                    CatalogCard(book, Modifier.weight(1f).clickable { onOpen(book.id) })
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** A genre page (`CatalogGenreView`): every top-level book of the shelf. */
@Composable
fun CatalogGenreScreen(navController: NavController, id: String, viewModel: CatalogViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val shelf = CatalogShelf.byId(id)
    val books = state.catalog.shelfBooks.filter { id in it.shelves }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(140.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        modifier = Modifier.fillMaxSize().testTag("catalog.genre"),
    ) {
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Text(
                stringResource(shelf?.title ?: R.string.catalog),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        items(books, key = { it.id }) { book ->
            CatalogCard(book, Modifier.clickable { navController.navigate(Route.CatalogBook(book.id)) })
        }
    }
}

/** The import queue (`CatalogRequestsView`): every started import with its status. */
@Composable
fun CatalogRequestsScreen(navController: NavController, viewModel: CatalogViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val requests = state.catalog.pending.values.sortedBy { it.book.title }
    LazyColumn(Modifier.fillMaxSize().testTag("catalog.requests-list")) {
        items(requests, key = { it.book.id }) { request ->
            Column(
                Modifier.fillMaxWidth().clickable { navController.navigate(Route.CatalogBook(request.book.id)) }
                    .padding(horizontal = 16.dp, vertical = 12.dp).testTag("catalog.request.${request.book.id}"),
            ) {
                Text(request.book.title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    alignmentStatusLine(request.job),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private const val SHELF_PREVIEW = 20
