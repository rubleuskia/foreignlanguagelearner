package com.rubleuskia.foreignlanguagelearner.ui.catalog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.catalog.PendingImport
import com.rubleuskia.foreignlanguagelearner.core.book.CatalogChapterNames
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.cloud.alignmentRemainingText
import com.rubleuskia.foreignlanguagelearner.ui.cloud.alignmentStatusText
import com.rubleuskia.foreignlanguagelearner.ui.common.BookCreditsView
import com.rubleuskia.foreignlanguagelearner.ui.common.BookLicenseNote
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumOfferSheet

private const val PROGRESS_TOTAL = 100f

/** A book page (`CatalogDetailView`): the card, the import state, the excerpt, the chapters and the collection. */
@Composable
fun CatalogDetailScreen(navController: NavController, id: String, viewModel: CatalogViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val book = state.book(id)
    if (book == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // Opened from outside the list, as from cloud alignment: the catalog may still be on its way.
            if (state.catalog.loading) CatalogFirstLoad() else Text(stringResource(R.string.no_books_found))
        }
        return
    }
    LaunchedEffect(book.id) { viewModel.loadDetail(book) }
    val uriHandler = LocalUriHandler.current
    val existing = state.existing(book)
    PremiumOfferSheet(state.catalog.limit, onDismiss = viewModel::dismissLimit) {
        if (existing == null) viewModel.start(book)
    }
    val pending = state.catalog.pending[book.id]
    val detail = state.catalog.details[book.id] ?: book.takeIf { it.chapters != null }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("catalog.detail"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(book.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Box(
            Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) { CatalogCard(book, state.catalog, Modifier.width(210.dp)) }
        book.parentTitle?.let {
            Text(
                stringResource(R.string.part_of, it),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (book.genres.isNotEmpty()) {
            Text(
                book.genres.joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(pluralStringResource(R.plurals.d_chapters, book.chapterCount, book.chapterCount))
        ImportControls(book, state, existing, pending, navController, viewModel)
        state.catalog.error?.let { Text(localizedMessage(it).orEmpty(), color = MaterialTheme.colorScheme.error) }
        if (book.prepared == null) {
            TextButton(
                onClick = { uriHandler.openUri(book.sourceURL) },
            ) { Text(stringResource(R.string.source_wolne_lektury)) }
            BookLicenseNote()
        } else {
            book.prepared?.metadata?.credits?.let { BookCreditsView(it) }
        }
        detail?.excerpt?.takeIf { it.isNotEmpty() }?.let { excerpt ->
            Text(stringResource(R.string.excerpt), style = MaterialTheme.typography.titleMedium)
            Text(
                excerpt,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("catalog.excerpt"),
            )
        }
        detail?.chapters?.let { chapters ->
            for (name in CatalogChapterNames.numbered(CatalogChapterNames.short(chapters, book.title, book.author))) {
                Text(name, style = MaterialTheme.typography.bodyMedium)
            }
        }
        CollectionWorks(state.catalog.books.filter { it.parentID == book.id }) {
            navController.openPage(Route.CatalogBook(it.id))
        }
    }
}

/** The works of a collection, each opening its own page. */
@Composable
private fun CollectionWorks(works: List<CatalogBook>, onOpen: (CatalogBook) -> Unit) {
    if (works.isEmpty()) return
    Text(
        stringResource(R.string.works_in_this_collection),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
    )
    for (work in works) {
        Text(
            work.title,
            Modifier.fillMaxWidth().clickable { onOpen(work) }.padding(vertical = 8.dp),
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** The import state of the book: "Open book", the progress of a request, or the button that starts one. */
@Composable
private fun ImportControls(
    book: CatalogBook,
    state: CatalogUiState,
    existing: LearningItemEntity?,
    pending: PendingImport?,
    navController: NavController,
    viewModel: CatalogViewModel,
) {
    when {
        existing != null -> {
            OutlinedButton(
                onClick = { navController.openPage(Route.BookDetail(existing.id.toString())) },
                modifier = Modifier.testTag("catalog.open-book"),
            ) { Text(stringResource(R.string.open_book)) }
            if (pending?.job?.state == CloudAlignmentStatus.SUCCEEDED_WITH_REVIEW) ReviewHint()
        }
        book.id in state.catalog.downloading -> InlineProgress(stringResource(R.string.downloading_and_verifying))
        pending != null -> {
            val job = pending.job
            Text(alignmentStatusText(job), modifier = Modifier.testTag("catalog.status"))
            LinearProgressIndicator(
                progress = { job.progress / PROGRESS_TOTAL },
                modifier = Modifier.fillMaxWidth(),
            )
            alignmentRemainingText(job)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("catalog.remaining"),
                )
            }
            job.errorCode?.takeIf { it.isNotEmpty() }?.let {
                Text(
                    localizedMessage(CloudAlignmentClient.catalogMessage(it)).orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (job.succeeded) {
                if (job.state == CloudAlignmentStatus.SUCCEEDED_WITH_REVIEW) ReviewHint()
                Button(onClick = { viewModel.download(book) }, modifier = Modifier.testTag("catalog.import")) {
                    Text(stringResource(R.string.download_and_import_book))
                }
            } else if (job.terminal) {
                StartButton(book, viewModel)
            }
        }
        book.prepared != null -> Button(
            onClick = { viewModel.download(book) },
            modifier = Modifier.testTag("catalog.import"),
        ) {
            Text(stringResource(R.string.add_to_library))
        }
        else -> StartButton(book, viewModel)
    }
}

@Composable
private fun ReviewHint() {
    Text(
        stringResource(R.string.listen_to_the_result_and_review_uncertain_word_timings),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun StartButton(book: CatalogBook, viewModel: CatalogViewModel) {
    Button(onClick = { viewModel.start(book) }, modifier = Modifier.testTag("catalog.start")) {
        Text(stringResource(R.string.add_to_library))
    }
}
