package com.rubleuskia.foreignlanguagelearner.ui.reader

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.QuestionQuota
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionKind
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionLimits
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionRequest
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.translation.SentenceQuestionGateway
import com.rubleuskia.foreignlanguagelearner.reader.DockAudioState
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSentenceTranslation
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The "Ask about the sentence" sheet (`docs/PARALLEL_TEXT.md` §3): one sentence of the book, the phrase selected
 * in it, the four kinds of question and a free one, the answer of [SentenceQuestionGateway] and the two saves.
 * Repeating a question is answered from the gateway's cache without spending a question; the sheet closes with
 * the reader.
 */
class SentenceQuestionActions(
    private val scope: CoroutineScope,
    private val gateway: SentenceQuestionGateway,
    private val dictionary: ReaderDictionaryActions,
    private val selection: ReaderSelectionActions,
    private val source: () -> SelectionSource?,
) {
    enum class Status { IDLE, THINKING, READY, FAILED }

    /** A question as sent: the kind and, for a free question, its text. */
    data class Asked(val kind: SentenceQuestionKind, val question: String?, val label: String)

    data class State(
        val sentence: ReaderSentenceTranslation,
        /** The phrase selected inside the sentence, or `null` when the selection is the whole sentence. */
        val selectedText: String?,
        val preview: SelectionTranslationPreview,
        val question: String = "",
        val asked: Asked? = null,
        val status: Status = Status.IDLE,
        val answer: String? = null,
        /** The English `userMessage` of the failure; the sheet localizes it. */
        val failureMessage: String? = null,
        /** The failure's code: a spent quota hides "Retry", a missing setup links to "How to get translations". */
        val failureCode: ContextAnalysisError? = null,
        val quota: QuestionQuota? = null,
        val inDictionary: Boolean = false,
        val adding: Boolean = false,
        val saving: Boolean = false,
        val answerSaved: Boolean = false,
        /** A storage error of a save; the sheet localizes it. */
        val errorMessage: LocalizableMessage? = null,
        val audio: DockAudioState? = null,
    ) {
        val canAsk: Boolean get() = status != Status.THINKING
        val hasSelection: Boolean get() = selectedText != null
    }

    private val mutable = MutableStateFlow<State?>(null)
    private var askJob: Job? = null
    private var audioJob: Job? = null

    val state: StateFlow<State?> = mutable.asStateFlow()

    /** Opens the sheet for the sentence around [current]; nothing without a sentence or a document. */
    fun open(current: ReaderTextSelection) {
        val sentence = current.sentence ?: return
        val preview = selection.sentencePreview(sentence) ?: return
        val context = source() ?: return
        val selected = current.text.takeIf { current.range != sentence.range && sentence.text.contains(it) }
        close()
        mutable.value = State(sentence, selected, preview)
        scope.launch {
            val inDictionary = runCatching { dictionary.isInDictionary(preview) }.getOrDefault(false)
            mutable.update { it?.copy(inDictionary = inDictionary) }
        }
        if (context.timed) {
            audioJob = scope.launch {
                selection.sentenceAudio().collect { audio -> mutable.update { it?.copy(audio = audio) } }
            }
        }
    }

    fun close() {
        askJob?.cancel()
        askJob = null
        audioJob?.cancel()
        audioJob = null
        mutable.value = null
    }

    fun setQuestion(text: String) = mutable.update { it?.copy(question = text) }

    /** One of the chips; [label] is the localized chip text, kept for "Save answer". */
    fun ask(kind: SentenceQuestionKind, label: String) {
        val current = mutable.value ?: return
        if (kind == SentenceQuestionKind.CUSTOM) return askCustom(label)
        if (kind.needsSelection && current.selectedText == null) return
        submit(Asked(kind, null, label))
    }

    /** "Send": the free question, at most 300 UTF-16 units. */
    fun askCustom(label: String) {
        val current = mutable.value ?: return
        val question = SwiftText.trimWhitespaceAndNewlines(current.question)
        if (question.isEmpty()) return
        if (question.length > SentenceQuestionLimits.MAXIMUM_QUESTION_UTF16) {
            mutable.update {
                it?.copy(
                    status = Status.FAILED,
                    failureMessage = SentenceQuestionLimits.SHORTEN_QUESTION_MESSAGE,
                    failureCode = null,
                )
            }
            return
        }
        submit(Asked(SentenceQuestionKind.CUSTOM, question, label.ifBlank { question }))
    }

    fun retry() {
        val asked = mutable.value?.asked ?: return
        submit(asked)
    }

    fun listen() {
        val current = mutable.value ?: return
        if (current.audio?.isPlaying == true) selection.pause() else selection.listen(sentence = true)
    }

    /** "Add to Dictionary with audio": the sentence with its audio range and cached translation. */
    fun addToDictionary() {
        val current = mutable.value ?: return
        if (current.inDictionary || current.adding) return
        mutable.update { it?.copy(adding = true, errorMessage = null) }
        scope.launch {
            try {
                dictionary.addFromSelection(current.preview)
                mutable.update { it?.copy(inDictionary = true, adding = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                mutable.update { it?.copy(adding = false, errorMessage = error.localizableMessage) }
            }
        }
    }

    /** "Save answer": the question and answer go to the note of the sentence's entry (created when needed). */
    fun saveAnswer() {
        val current = mutable.value ?: return
        val asked = current.asked ?: return
        val answer = current.answer ?: return
        if (current.saving || current.answerSaved) return
        mutable.update { it?.copy(saving = true, errorMessage = null) }
        scope.launch {
            try {
                dictionary.saveAnswer(current.preview, asked.question ?: asked.label, answer)
                mutable.update { it?.copy(saving = false, answerSaved = true, inDictionary = true) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                mutable.update { it?.copy(saving = false, errorMessage = error.localizableMessage) }
            }
        }
    }

    private fun submit(asked: Asked) {
        val current = mutable.value ?: return
        val context = source() ?: return
        askJob?.cancel()
        mutable.update {
            it?.copy(
                asked = asked,
                status = Status.THINKING,
                answer = null,
                failureMessage = null,
                failureCode = null,
                answerSaved = false,
            )
        }
        val request = SentenceQuestionRequest(
            sentence = current.sentence.text,
            selectedText = current.selectedText,
            kind = asked.kind,
            question = asked.question,
            sourceLanguage = context.item.sourceLanguageCode,
            targetLanguage = TARGET_LANGUAGE,
        )
        askJob = scope.launch {
            try {
                val result = gateway.ask(request)
                mutable.update {
                    it?.copy(status = Status.READY, answer = result.answer, quota = result.quota ?: it.quota)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: ContextAnalysisException) {
                mutable.update {
                    it?.copy(status = Status.FAILED, failureMessage = error.error.userMessage, failureCode = error.error)
                }
            }
        }
    }

    private companion object {
        const val TARGET_LANGUAGE = "ru"
    }
}
