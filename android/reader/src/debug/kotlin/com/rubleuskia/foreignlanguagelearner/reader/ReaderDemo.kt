package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.core.learning.BookSentenceRanges
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.VocabularyTokenizer
import kotlinx.coroutines.delay

/**
 * A self-contained reader for debug builds: a sample timed chapter, a simulated player that moves
 * the active cue every 2.5 s, the "Aa" menu, both layouts, the selection dock and the toast. The
 * app can show it from a debug entry point before the real reader screen is wired in.
 */
@Composable
fun ReaderDemo(modifier: Modifier = Modifier) {
    val document = remember { sampleDocument() }
    val text = remember(document) { ReaderText.of(document) }
    val index = remember(text) { VocabularyTokenizer.textIndex(text.text) }
    val known = remember(index) { index.uniqueForms.filter { it.length <= 4 }.toSet() }
    val model = remember { ReaderSelectionModel() }
    var fontScale by remember { mutableStateOf(ReaderFontScale.DEFAULT) }
    var layout by remember { mutableStateOf(ReaderTextLayout.PAGES) }
    var showsNewWords by remember { mutableStateOf(true) }
    var parallelText by remember { mutableStateOf(ParallelTextMode.OFF) }
    var onlyNewWords by remember { mutableStateOf(true) }
    var audioFirst by remember { mutableStateOf(true) }
    var prefetch by remember { mutableStateOf(false) }
    var activeCue by remember { mutableStateOf<Int?>(null) }
    var following by remember { mutableStateOf(true) }
    var followGeneration by remember { mutableIntStateOf(0) }
    var readingOffset by remember { mutableStateOf<Int?>(null) }
    var playing by remember { mutableStateOf(false) }
    var inDictionary by remember { mutableStateOf(false) }
    val translated = remember(text) {
        ParallelTextLayout.blockRanges(text).take(DEMO_TRANSLATED).map { TranslatedSentence(it, "Перевод предложения") }
    }

    LaunchedEffect(playing) {
        while (playing) {
            delay(2_500)
            activeCue = ((activeCue ?: -1) + 1) % text.cues.size
        }
    }

    val vocabulary = ReaderVocabulary(index = if (showsNewWords) index else null, knownForms = known, language = "en")
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Reader demo", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { playing = !playing }) { Text(if (playing) "Stop" else "Play") }
            ReaderDisplayMenu(
                fontScale = fontScale,
                onFontScaleChange = { fontScale = it },
                layout = layout,
                onLayoutChange = {
                    layout = it
                    model.clear()
                },
                showsNewWords = showsNewWords,
                onShowsNewWordsChange = { showsNewWords = it },
                parallelText = ParallelTextOptions(
                    parallelText,
                    onlyNewWords,
                    audioFirst,
                    prefetch,
                    allowsColumns = true,
                ),
                parallelTextCallbacks = ParallelTextCallbacks(
                    onModeChange = { parallelText = it },
                    onOnlyNewWordsChange = { onlyNewWords = it },
                    onAudioFirstChange = { audioFirst = it },
                    onPrefetchChange = { prefetch = it },
                ),
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val follow = {
                following = true
                followGeneration += 1
            }
            if (layout == ReaderTextLayout.PAGES) {
                BookPagedTranscript(
                    text = text,
                    fontScale = fontScale,
                    vocabulary = vocabulary,
                    translations = if (parallelText.translates) translated else emptyList(),
                    parallelText = parallelText,
                    activeCue = activeCue,
                    following = following,
                    followGeneration = followGeneration,
                    onFollowingChanged = { following = it },
                    onFollowAudio = follow,
                    initialReadingOffset = readingOffset,
                    onReadingOffsetChanged = { readingOffset = it },
                    selectionClearGeneration = model.clearGeneration,
                    onSelectionChange = model::update,
                )
            } else {
                VerticalTranscript(
                    text = text,
                    fontScale = fontScale,
                    vocabulary = vocabulary,
                    translatedSentences = if (parallelText.translates) translated.map { it.range } else emptyList(),
                    activeCue = activeCue,
                    following = following,
                    followGeneration = followGeneration,
                    onFollowingChanged = { following = it },
                    onFollowAudio = follow,
                    initialReadingOffset = readingOffset,
                    onReadingOffsetChanged = { readingOffset = it },
                    selectionClearGeneration = model.clearGeneration,
                    onSelectionChange = model::update,
                )
            }
            model.toast?.let { toast ->
                ReaderDictionaryToast(
                    toast = toast,
                    onUndo = {
                        inDictionary = false
                        model.toast = null
                    },
                    onLearnHow = { model.toast = null },
                    onDismiss = { model.toast = null },
                    modifier = Modifier.align(Alignment.TopCenter).padding(16.dp),
                )
            }
            model.selection?.let { selection ->
                ReaderSelectionDock(
                    selection = selection,
                    quickTranslation = if (inDictionary) "(saved translation)" else null,
                    inDictionary = inDictionary,
                    canAdd = true,
                    canExplain = true,
                    audio = DockAudioState(isPlaying = false),
                    onAdd = {
                        inDictionary = true
                        model.toast = ReaderSelectionModel.Toast(canUndo = true)
                        model.clear()
                    },
                    onExplain = { model.sheetRequest = ReaderSelectionModel.SheetRequest(selection) },
                    onListen = {},
                    onSentence = {},
                    onCopy = {},
                    onClose = { model.clear() },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
                )
            }
        }
    }
}

private const val SAMPLE_CUES = 24
private const val DEMO_TRANSLATED = 6
private const val CUE_SECONDS = 2.5
private const val CUE_LENGTH = 2.4

private fun sampleDocument(): TranscriptDocument {
    val sentences = listOf(
        "The little prince sat down on a stone and looked up at the sky.",
        "You are beautiful, but you are empty, he said to the roses.",
        "One could not die for you; my rose is more important than all of you.",
        "It is the time you have wasted for your rose that makes your rose so important.",
        "What is essential is invisible to the eye, the fox repeated.",
        "Men have forgotten this truth, but you must not forget it.",
        "You become responsible, forever, for what you have tamed.",
        "I am responsible for my rose, the little prince repeated, so that he would be sure to remember.",
    )
    val segments = (0 until SAMPLE_CUES).map { index ->
        val sentence = sentences[index % sentences.size]
        TranscriptSegment(
            index * CUE_SECONDS,
            index * CUE_SECONDS + CUE_LENGTH,
            "$sentence ${sentence.lowercase().replaceFirstChar { it.uppercase() }}",
        )
    }
    return TranscriptDocument(segments)
}
