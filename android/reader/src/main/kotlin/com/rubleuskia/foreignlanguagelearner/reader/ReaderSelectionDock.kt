package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Why the dock shows no quick translation. */
enum class MissingTranslation {
    /** The language packs are not on this device. */
    LANGUAGES,
    DOWNLOADING,
    DOWNLOAD_FAILED,

    /** The pair is not offered, or the engine gave nothing for this text. */
    UNAVAILABLE,
}

/** What the dock shows under the selected text; both are null while the answer is not known. */
data class QuickTranslation(val text: String? = null, val missing: MissingTranslation? = null)

/**
 * The actions for a selection (`ReaderSelectionDock` on iOS): the selected text, a quick
 * translation or why there is none, the sentence's saved translation as a third line, "Add to
 * Dictionary" (or "In Dictionary"), Explain, Listen or Pause, Sentence (when a saved sentence
 * translation exists), Ask (when the sentence is known and short enough for a question), Copy and
 * close. The dock holds no services: every button is a callback, and `canAdd` reflects
 * whether the host has a preview to act on. Explain needs nothing else: its sheet says how to get translations when
 * they are not set up. The [compact] form, for a phone on its side, drops the gaps between
 * the rows and scrolls when it is still taller than the room it gets; its height must be bounded. A tablet is read
 * from farther away: larger text in the middle of the card.
 */
@Composable
fun ReaderSelectionDock(
    selection: ReaderTextSelection,
    quickTranslation: QuickTranslation,
    inDictionary: Boolean,
    canAdd: Boolean,
    audio: DockAudioState?,
    onAdd: () -> Unit,
    onExplain: () -> Unit,
    onListen: () -> Unit,
    onSentence: () -> Unit,
    onCopy: () -> Unit,
    onClose: () -> Unit,
    onDownloadLanguages: () -> Unit,
    modifier: Modifier = Modifier,
    onAsk: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    val sentence = selection.sentence
    val tablet = !compact && LocalConfiguration.current.smallestScreenWidthDp >= TABLET_WIDTH
    val rowSpacing = if (compact) 0.dp else if (tablet) 16.dp else 8.dp
    val sidePadding = if (tablet) 24.dp else 14.dp
    val actionPadding = if (compact) PaddingValues(horizontal = 12.dp) else ButtonDefaults.ContentPadding
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("reader.selection.dock"),
        shape = RoundedCornerShape(DOCK_CORNER),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        shadowElevation = 8.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier
                .then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(
                    start = sidePadding,
                    end = sidePadding,
                    top = if (tablet) 16.dp else 8.dp,
                    bottom = if (compact) 4.dp else if (tablet) 20.dp else 12.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(rowSpacing),
        ) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // As wide as the close button, so that the text stands in the middle of the card.
                if (tablet) Spacer(Modifier.width(CLOSE_SIZE))
                SelectionTexts(selection, quickTranslation, tablet, onDownloadLanguages, Modifier.weight(1f))
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(
                        CLOSE_SIZE,
                    ).testTag("reader.selection.close").readerAnchor("reader.selection.close"),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.reader_clear_selection),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(
                onClick = onAdd,
                enabled = !inDictionary && canAdd,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 36.dp)
                    .testTag("reader.selection.add")
                    .readerAnchor("reader.selection.add"),
            ) {
                Icon(if (inDictionary) Icons.Filled.CheckCircle else Icons.Filled.AddCircle, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(
                        if (inDictionary) R.string.reader_in_dictionary else R.string.reader_add_to_dictionary,
                    ),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(rowSpacing),
            ) {
                val explainHint = stringResource(R.string.reader_translate_in_context)
                OutlinedButton(
                    onClick = onExplain,
                    contentPadding = actionPadding,
                    enabled = canAdd,
                    modifier = Modifier
                        .testTag("reader.selection.explain")
                        .semantics { contentDescription = explainHint }
                        .readerAnchor("reader.selection.explain"),
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.reader_explain), maxLines = 1)
                }
                if (audio != null) {
                    OutlinedButton(
                        onClick = onListen,
                        contentPadding = actionPadding,
                        modifier = Modifier.testTag("reader.selection.listen").readerAnchor("reader.selection.listen"),
                    ) {
                        Icon(
                            if (audio.isPlaying) Icons.Filled.Pause else Icons.Filled.VolumeUp,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(if (audio.isPlaying) R.string.reader_pause else R.string.reader_listen),
                            maxLines = 1,
                        )
                    }
                }
                if (sentence?.translation != null) {
                    val sentenceLabel = stringResource(R.string.reader_sentence_translation)
                    OutlinedButton(
                        onClick = onSentence,
                        contentPadding = actionPadding,
                        modifier = Modifier
                            .testTag("reader.selection.sentence")
                            .semantics { contentDescription = sentenceLabel }
                            .readerAnchor("reader.selection.sentence"),
                    ) {
                        Icon(Icons.Filled.FormatQuote, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.reader_sentence), maxLines = 1)
                    }
                }
                if (onAsk != null && sentence != null && sentence.text.length <= ASK_SENTENCE_LIMIT) {
                    OutlinedButton(
                        onClick = onAsk,
                        contentPadding = actionPadding,
                        modifier = Modifier.testTag("reader.selection.ask").readerAnchor("reader.selection.ask"),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.reader_ask), maxLines = 1)
                    }
                }
                OutlinedButton(
                    onClick = onCopy,
                    contentPadding = actionPadding,
                    modifier = Modifier.testTag("reader.selection.copy").readerAnchor("reader.selection.copy"),
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.reader_copy))
                }
            }
        }
    }
}

/** The selected text, its quick translation or why there is none, and the saved translation of the sentence. */
@Composable
private fun SelectionTexts(
    selection: ReaderTextSelection,
    quickTranslation: QuickTranslation,
    tablet: Boolean,
    onDownloadLanguages: () -> Unit,
    modifier: Modifier,
) {
    val typography = MaterialTheme.typography
    val align = if (tablet) TextAlign.Center else TextAlign.Start
    Column(
        modifier,
        horizontalAlignment = if (tablet) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(if (tablet) 10.dp else 2.dp),
    ) {
        Text(
            selection.text,
            style = if (tablet) {
                typography.headlineMedium.copy(
                    fontFamily = FontFamily.Serif,
                )
            } else {
                typography.titleMedium
            },
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = align,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("reader.selection.text"),
        )
        if (quickTranslation.text != null) {
            Text(
                quickTranslation.text,
                style = if (tablet) typography.titleLarge else typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = align,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("reader.selection.translation"),
            )
        } else {
            NoQuickTranslation(quickTranslation.missing, tablet, onDownloadLanguages)
        }
        selection.sentence?.translation?.let { translation ->
            Text(
                translation,
                style = if (tablet) typography.titleMedium else typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = align,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("reader.selection.sentence-translation"),
            )
        }
    }
}

/** Says what is [missing] and what to do about it; until that is known, how to extend the selection. */
@Composable
private fun NoQuickTranslation(missing: MissingTranslation?, tablet: Boolean, onDownloadLanguages: () -> Unit) {
    val message = when (missing) {
        null -> R.string.reader_extend_hint
        MissingTranslation.LANGUAGES -> R.string.reader_translation_languages_missing
        MissingTranslation.DOWNLOADING -> R.string.reader_downloading_languages
        MissingTranslation.DOWNLOAD_FAILED -> R.string.reader_languages_not_downloaded
        MissingTranslation.UNAVAILABLE -> R.string.reader_no_quick_translation
    }
    Text(
        stringResource(message),
        style = if (tablet) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = if (tablet) TextAlign.Center else TextAlign.Start,
        modifier = if (missing == null) Modifier else Modifier.testTag("reader.selection.no-translation"),
    )
    if (missing == MissingTranslation.LANGUAGES || missing == MissingTranslation.DOWNLOAD_FAILED) {
        TextButton(
            onClick = onDownloadLanguages,
            contentPadding = PaddingValues(horizontal = 4.dp),
            modifier = Modifier.heightIn(min = 44.dp).testTag("reader.selection.download-languages"),
        ) {
            Icon(Icons.Filled.Download, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.reader_download_languages))
        }
    }
}

/**
 * "Added to Dictionary · Undo" or an error above the player (`ReaderDictionaryToast`). Disappears
 * after 4 s, 8 s when it offers "Learn how"; `onDismiss` tells the host to drop it.
 */
@Composable
fun ReaderDictionaryToast(
    toast: ReaderSelectionModel.Toast,
    failure: String?,
    onUndo: () -> Unit,
    onLearnHow: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(toast.id) {
        delay(TOAST_MILLIS)
        if (toast.needsSetup) delay(TOAST_MILLIS)
        onDismiss()
    }
    val isError = !toast.canUndo
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = TOAST_BORDER_ALPHA), RoundedCornerShape(18.dp))
            .testTag("reader.toast"),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                if (isError) Icons.Filled.Warning else Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    failure ?: stringResource(R.string.reader_added_to_dictionary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (toast.needsSetup) {
                    Text(
                        stringResource(R.string.reader_translation_not_set_up),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (toast.needsSetup) {
                TextButton(
                    onClick = onLearnHow,
                    modifier = Modifier.heightIn(min = 44.dp).testTag("reader.toast.settings"),
                ) {
                    Text(stringResource(R.string.reader_learn_how))
                }
            }
            if (toast.canUndo) {
                TextButton(onClick = onUndo, modifier = Modifier.heightIn(min = 44.dp).testTag("reader.toast.undo")) {
                    Text(stringResource(R.string.reader_undo))
                }
            }
        }
    }
}

private val DOCK_CORNER = 16.dp
private val CLOSE_SIZE = 44.dp
private const val TABLET_WIDTH = 600

/** `docs/PARALLEL_TEXT.md` §2: a question needs the sentence to fit the request (1400 UTF-16 units). */
private const val ASK_SENTENCE_LIMIT = 1_400
private const val TOAST_MILLIS = 4_000L
private const val TOAST_BORDER_ALPHA = 0.4f
