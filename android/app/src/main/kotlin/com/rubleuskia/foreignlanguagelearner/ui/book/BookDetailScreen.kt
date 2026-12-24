package com.rubleuskia.foreignlanguagelearner.ui.book

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.repository.BookChapter
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.BookCoverImage
import com.rubleuskia.foreignlanguagelearner.ui.common.BookProgressBar
import com.rubleuskia.foreignlanguagelearner.ui.common.BookStatisticBar
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.languageName
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.library.BookVocabularyBadge
import com.rubleuskia.foreignlanguagelearner.ui.library.YouTubeBadge
import com.rubleuskia.foreignlanguagelearner.ui.library.coverFile
import com.rubleuskia.foreignlanguagelearner.ui.library.resumeLabel
import java.util.UUID

private val COVER_HEIGHT = 260.dp
private const val COVER_HEIGHT_FRACTION = 0.45f

/**
 * The height of the blurred-cover header: 260 dp as on iOS, but never more than [COVER_HEIGHT_FRACTION] of the
 * page, so a phone on its side still shows the metadata and the Continue button under it.
 */
fun bookCoverHeight(availableHeight: Dp): Dp = minOf(COVER_HEIGHT, availableHeight * COVER_HEIGHT_FRACTION)

/**
 * "About book": cover, metadata, progress, word statistics, provenance, Continue, chapters (`BookDetailView`).
 * [onMissing] runs when the book is gone: the pushed page pops, the pane of the wide library clears its selection.
 */
@Composable
fun BookDetailScreen(
    navController: NavController,
    itemID: String,
    modifier: Modifier = Modifier,
    onMissing: () -> Unit = { navController.popBackStack() },
    viewModel: BookDetailViewModel = hiltViewModel<BookDetailViewModel, BookDetailViewModel.Factory>(
        key = "book.$itemID",
    ) { factory -> factory.create(UUID.fromString(itemID)) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val item = state.item
    if (item == null) {
        if (state.missing) onMissing()
        return
    }
    val directory = viewModel.bookDirectory()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val coverHeight = bookCoverHeight(maxHeight)
        BookDetailContent(navController, state, item, directory, coverHeight, viewModel)
    }
    MessageAlert(stringResource(R.string.book), localizedMessage(state.error), onDismiss = viewModel::clearError)
}

@Composable
@Suppress("LongParameterList")
private fun BookDetailContent(
    navController: NavController,
    state: BookDetailUiState,
    item: LearningItemEntity,
    directory: java.io.File,
    coverHeight: Dp,
    viewModel: BookDetailViewModel,
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("book.detail")) {
        Box(Modifier.fillMaxWidth().height(coverHeight)) {
            BookCoverImage(
                Modifier.fillMaxSize(),
                file = coverFile(item, directory),
                bundledName = item.bundledCoverName,
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color.Transparent, MaterialTheme.colorScheme.background)),
                ),
            )
            Row(
                Modifier.fillMaxWidth().align(Alignment.BottomStart).padding(20.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(item.title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                LibraryItemMenu(
                    item = item,
                    onUpdate = {
                        navController.navigate(
                            Route.ImportWizard(itemID = item.id.toString(), action = it.raw),
                        )
                    },
                    onUpdateSubtitles = {
                        navController.navigate(Route.YouTubeImport(replacingItemID = item.id.toString()))
                    },
                    onFiles = { navController.navigate(Route.BookFiles(item.id.toString())) },
                )
            }
        }
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Metadata(item)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.reading_progress),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(Formatting.percent(item.readingProgress), style = MaterialTheme.typography.bodyMedium)
                }
                BookProgressBar(item.readingProgress)
            }
            WordStatistics(state, viewModel::retryReadWords)
            state.provenance?.let { ProvenanceSection(it) }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Button(
                    onClick = { navController.navigate(Route.reader(item)) },
                    modifier = Modifier.fillMaxWidth().testTag("book.continue"),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Text(stringResource(R.string.continue_), Modifier.padding(start = 8.dp))
                }
                Text(
                    resumeLabel(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (state.chapters.isNotEmpty()) {
                Chapters(state, item, directory, onOrder = viewModel::setUnreadFirst) { chapter ->
                    viewModel.openChapter(chapter) { navController.navigate(Route.reader(item)) }
                }
            }
        }
    }
}

@Composable
private fun Metadata(item: LearningItemEntity) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val style = MaterialTheme.typography.bodySmall
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        if (item.youtubeVideoID != null) YouTubeBadge()
        Text(languageName(item.sourceLanguageCode), style = style, color = color)
        if (item.tracks.isNotEmpty()) {
            Text(
                pluralStringResource(R.plurals.d_chapters, item.tracks.size, item.tracks.size),
                style = style,
                color = color,
            )
        }
        if (item.hasAudio) {
            Icon(Icons.Filled.Headphones, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Text(Formatting.time(item.duration), style = style, color = color)
        }
    }
}

@Composable
private fun WordStatistics(state: BookDetailUiState, onRetry: () -> Unit) {
    val item = state.item ?: return
    val summary = state.summary
    val secondary = MaterialTheme.colorScheme.secondary
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.testTag("book.statistics")) {
        when {
            summary != null && !state.vocabulary.summariesUpdating -> {
                val read = state.readWords
                when {
                    read.count != null -> Row(Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(R.string.read_words_d, read.count),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            stringResource(R.string.unread_words_d, (summary.total - read.count).coerceAtLeast(0)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    read.failed -> TextButton(onClick = onRetry) { Text(stringResource(R.string.retry_word_count)) }
                    else -> InlineProgress(stringResource(R.string.counting_words))
                }
                BookStatisticBar(
                    stringResource(R.string.new_words),
                    summary.new,
                    summary.total,
                    MaterialTheme.colorScheme.primary,
                )
                BookStatisticBar(stringResource(R.string.saved_phrases), state.phrases, state.phraseTotal, secondary)
                BookStatisticBar(
                    stringResource(R.string.studied_words),
                    summary.total - summary.new,
                    summary.total,
                    MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    pluralStringResource(R.plurals.d_unique_words, summary.total, summary.total),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.vocabulary.bookErrors[item.id] != null -> BookVocabularyBadge(item, state.vocabulary, onRebuild = {})
            item.hasText -> InlineProgress(stringResource(R.string.counting_words))
            else -> {
                Text(
                    stringResource(R.string.word_statistics_require_book_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BookStatisticBar(stringResource(R.string.saved_phrases), state.phrases, state.phraseTotal, secondary)
            }
        }
    }
}

@Composable
private fun ProvenanceSection(info: ProvenanceInfo) {
    var expanded by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    Column {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.source_and_license),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            Icon(Icons.Filled.ExpandMore, contentDescription = null)
        }
        if (expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                Text(info.provider, style = MaterialTheme.typography.titleSmall)
                if (info.isWolneLektury) {
                    TextButton(
                        onClick = { uriHandler.openUri(info.url) },
                    ) { Text(stringResource(R.string.source_wolne_lektury)) }
                }
                if (info.artists.isNotEmpty()) Text(info.artists, style = MaterialTheme.typography.bodyMedium)
                if (info.directors.isNotEmpty()) Text(info.directors, style = MaterialTheme.typography.bodyMedium)
                info.originalNotices?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                TextButton(
                    onClick = { uriHandler.openUri(LICENSE_URL) },
                ) { Text(stringResource(R.string.license_and_attribution)) }
            }
        }
    }
}

private const val LICENSE_URL = "https://wolnelektury.pl/info/zasady-wykorzystania/"

@Composable
private fun Chapters(
    state: BookDetailUiState,
    item: LearningItemEntity,
    directory: java.io.File,
    onOrder: (Boolean) -> Unit,
    onOpen: (BookChapter) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.chapters), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { menu = true }) {
                Text(stringResource(if (state.unreadFirst) R.string.unread_first else R.string.original_order))
                Icon(Icons.Filled.ExpandMore, contentDescription = null)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.original_order)) }, onClick = {
                    menu = false
                    onOrder(false)
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.unread_first)) }, onClick = {
                    menu = false
                    onOrder(true)
                })
            }
        }
        state.orderedChapters.forEach { chapter ->
            ChapterRow(chapter, item, directory) { onOpen(chapter) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun ChapterRow(chapter: BookChapter, item: LearningItemEntity, directory: java.io.File, onClick: () -> Unit) {
    val title = chapter.title ?: stringResource(R.string.chapter_d_0944240e, chapter.number)
    val status = stringResource(
        when {
            chapter.completed -> R.string.read_852b438f
            chapter.position > 0 -> R.string.in_progress
            else -> R.string.not_started
        },
    )
    val background = if (chapter.current) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 14.dp)
            .testTag("book.chapter.${chapter.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BookCoverImage(
            Modifier.size(66.dp, 78.dp).clip(RoundedCornerShape(10.dp)),
            file = coverFile(item, directory),
            bundledName = item.bundledCoverName,
        )
        Column(Modifier.weight(1f).padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth()) {
                Text(
                    status,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val position = if (chapter.completed) chapter.duration else chapter.position
                Text(
                    "${Formatting.time(position)} / ${Formatting.time(chapter.duration)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BookProgressBar(chapter.progress)
        }
        Icon(
            if (chapter.completed) Icons.Filled.Check else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = if (chapter.completed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
