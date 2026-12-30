package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackRate
import com.rubleuskia.foreignlanguagelearner.reader.DockAudioState
import com.rubleuskia.foreignlanguagelearner.ui.common.WordBreakdown
import com.rubleuskia.foreignlanguagelearner.ui.common.WordBreakdownActions
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplanations
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumOfferButton
import kotlinx.coroutines.delay

/**
 * `SelectionTranslationView` on iOS, as a bottom sheet: the original with its translation, which is what the sheet is
 * opened for, the phrase audio with its speed, the word breakdown, the source sentence, the book, and "Add to
 * Dictionary"; every text has its copy button. A failure for want of an account or the setting offers to sign in and
 * links to "How to get translations" instead of "Retry". The sheet opens at its full height and exists while
 * [ReaderSelectionActions.explanation] holds a request.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionExplanationSheet(
    selection: ReaderSelectionActions,
    onOpenTranslationHelp: () -> Unit,
    onSignIn: () -> Unit,
) {
    val explanation by selection.explanation.collectAsStateWithLifecycle()
    val current = explanation ?: return
    val state by current.state.collectAsStateWithLifecycle()
    val audio by selection.explanationAudio.collectAsStateWithLifecycle(initialValue = null)
    val words by selection.words.state.collectAsStateWithLifecycle()
    val rate by selection.phraseRate.collectAsStateWithLifecycle(initialValue = PlaybackRate.NORMAL)
    ModalBottomSheet(
        onDismissRequest = selection::closeExplanation,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("reader.explanation"),
    ) {
        SelectionExplanationContent(
            state = state,
            audio = audio,
            rate = rate,
            callbacks = ExplanationCallbacks(
                onSave = selection::saveFromExplanation,
                onClose = selection::closeExplanation,
                onRetry = selection::retryExplanation,
                onListen = { if (audio?.isPlaying == true) selection.pause() else selection.listenExplanation() },
                onRate = selection::setPhraseRate,
                onOpenTranslationHelp = onOpenTranslationHelp,
                onSignIn = onSignIn,
                onToggleWord = selection.words::toggle,
                onRetryWord = selection.words::retry,
            ),
            words = words,
        )
    }
}

/** The sheet's content, without the sheet: [audio] is `null` when the phrase has no audio on this device. */
@Composable
internal fun SelectionExplanationContent(
    state: ExplanationState,
    audio: DockAudioState?,
    rate: PlaybackRate,
    callbacks: ExplanationCallbacks,
    words: WordExplanations = WordExplanations(),
) {
    val wordActions =
        WordBreakdownActions(callbacks.onToggleWord, callbacks.onRetryWord, callbacks.onOpenTranslationHelp)
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            stringResource(if (state.saved) R.string.added_to_dictionary else R.string.translate_in_context),
            style = MaterialTheme.typography.titleMedium,
        )
        Section(stringResource(R.string.original)) {
            CopyableText(
                text = state.original,
                style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                tag = "preview.original",
                copyLabel = stringResource(R.string.copy_original),
                copyTag = "preview.copy-original",
            )
        }
        Section(stringResource(R.string.translation)) { Translation(state, callbacks) }
        Section(stringResource(R.string.phrase_audio)) { AudioRow(audio, rate, callbacks) }
        state.explanation?.takeIf { it.isNotEmpty() && state.status != ExplanationState.Status.FAILED }?.let {
            Section(stringResource(R.string.context_explanation)) {
                CopyableRow(
                    text = it,
                    copyLabel = stringResource(R.string.copy_word_explanations),
                    copyTag = "preview.copy-word-explanations",
                ) { WordBreakdown(it, state.wordRows, words, wordActions, Modifier.testTag("preview.explanation")) }
            }
        }
        when {
            !state.cached && state.sourceSentence != null -> Section(stringResource(R.string.source_sentence)) {
                CopyableText(
                    text = state.sourceSentence.orEmpty(),
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif),
                    tag = "preview.source-sentence",
                    copyLabel = stringResource(R.string.copy_source_sentence),
                    copyTag = "preview.copy-source-sentence",
                )
            }
            state.contextUnavailable -> Section(stringResource(R.string.source_context)) {
                Text(
                    stringResource(R.string.context_is_unavailable),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Section(
            stringResource(R.string.source),
        ) { Text(state.sourceTitle, style = MaterialTheme.typography.bodyMedium) }
        localizedMessage(state.errorMessage)?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = callbacks.onSave,
                enabled = !state.saved,
                modifier = Modifier.weight(1f).testTag("preview.add-to-dictionary"),
            ) {
                Text(stringResource(if (state.saved) R.string.added_to_dictionary else R.string.add_to_dictionary))
            }
            OutlinedButton(onClick = callbacks.onClose, modifier = Modifier.testTag("preview.close")) {
                Text(stringResource(R.string.close))
            }
        }
    }
}

/** `audioContent` on iOS: play or pause the phrase (or the sentence) and choose the speed. */
@Composable
private fun AudioRow(audio: DockAudioState?, rate: PlaybackRate, callbacks: ExplanationCallbacks) {
    if (audio == null) {
        Text(
            stringResource(R.string.audio_unavailable_on_this_device),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("preview.audio-unavailable"),
        )
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = callbacks.onListen, modifier = Modifier.testTag("preview.play-audio")) {
            Icon(if (audio.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(if (audio.isPlaying) R.string.pause else R.string.play))
        }
        Spacer(Modifier.weight(1f))
        PlaybackRateMenu(rate, callbacks.onRate, tag = "preview.rate")
    }
}

@Composable
private fun Translation(state: ExplanationState, callbacks: ExplanationCallbacks) {
    when (state.status) {
        ExplanationState.Status.IDLE, ExplanationState.Status.TRANSLATING -> if (state.translation != null) {
            Result(state)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.padding(2.dp).testTag("preview.progress"))
                Text(stringResource(R.string.translating_phrase), style = MaterialTheme.typography.bodyMedium)
            }
        }
        ExplanationState.Status.READY -> Result(state)
        ExplanationState.Status.FAILED -> Failure(state, callbacks)
    }
}

@Composable
private fun Failure(state: ExplanationState, callbacks: ExplanationCallbacks) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            localizedMessage(state.failureMessage).orEmpty(),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("preview.error"),
        )
        if (state.saved) {
            Text(
                stringResource(R.string.the_phrase_is_saved_its_translation_will_be_added_later),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.failureCode?.needsSetup == true) {
            Text(
                stringResource(R.string.contextual_translation_is_not_set_up),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.failureCode == ContextAnalysisError.UNAUTHORIZED) {
                Button(onClick = callbacks.onSignIn, modifier = Modifier.testTag("preview.sign-in")) {
                    Text(stringResource(R.string.sign_in))
                }
            }
            TextButton(
                onClick = callbacks.onOpenTranslationHelp,
                modifier = Modifier.testTag("preview.translation-settings"),
            ) {
                Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.how_to_get_translations))
            }
        } else if (state.failureCode?.needsPremium == true) {
            PremiumOfferButton("preview.premium", onRetry = callbacks.onRetry)
        } else if (state.failureCode?.allowsRetry != false) {
            TextButton(onClick = callbacks.onRetry, modifier = Modifier.testTag("preview.retry")) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
private fun Result(state: ExplanationState) = CopyableText(
    text = state.translation.orEmpty(),
    style = MaterialTheme.typography.bodyLarge,
    tag = "preview.translation",
    copyLabel = stringResource(R.string.copy_phrase_translation),
    copyTag = "preview.copy-translation",
)

@Composable
private fun CopyableText(text: String, style: TextStyle, tag: String, copyLabel: String, copyTag: String) =
    CopyableRow(text, copyLabel, copyTag) { Text(text, style = style, modifier = Modifier.testTag(tag)) }

/** `CopyableContentRow` on iOS: the content with a button beside it that copies [text] and shows a tick after it. */
@Composable
private fun CopyableRow(text: String, copyLabel: String, copyTag: String, content: @Composable () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MILLIS)
            copied = false
        }
    }
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) { content() }
        IconButton(
            onClick = {
                clipboard.setText(AnnotatedString(text))
                copied = true
            },
            modifier = Modifier.testTag(copyTag),
        ) {
            Icon(
                if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                contentDescription = if (copied) stringResource(R.string.copied) else copyLabel,
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
    }
}

private const val COPIED_MILLIS = 1_500L
