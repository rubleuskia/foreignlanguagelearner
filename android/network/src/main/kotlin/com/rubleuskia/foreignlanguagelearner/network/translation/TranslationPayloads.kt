package com.rubleuskia.foreignlanguagelearner.network.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisLimits
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.PageTranslationLimits
import com.rubleuskia.foreignlanguagelearner.core.context.PageTranslationRequest
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionKind
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionLimits
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionRequest
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What the listening exercise asks the backend for: the phrase and its dictionary translation (`ListeningInput`). */
@Serializable
data class ListeningInput(
    val phrase: String,
    val dictionaryTranslation: String,
    val sourceLanguage: String,
    val targetLanguage: String,
)

/**
 * Body of `v1/context-analyses` and `v1/word-explanations` on the account backend. The field set is the contract: the
 * server chooses the model and prompts and rejects any other field.
 */
@Serializable
data class TranslationPayload(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("selected_text") val selectedText: String,
    val context: String,
    @SerialName("selection_location_utf16") val selectionLocationUTF16: Int,
    @SerialName("selection_length_utf16") val selectionLengthUTF16: Int,
    @SerialName("source_language") val sourceLanguage: String,
    @SerialName("target_language") val targetLanguage: String,
    @SerialName("words_to_explain") val wordsToExplain: List<String>? = null,
    val lemma: String? = null,
) {
    constructor(request: ContextAnalysisRequest) : this(
        selectedText = request.selectedText,
        context = request.contextFragment,
        selectionLocationUTF16 = request.selectionLocationUTF16,
        selectionLengthUTF16 = request.selectionLengthUTF16,
        sourceLanguage = SourceLanguage.canonical(request.sourceLanguage),
        targetLanguage = request.targetLanguage,
        wordsToExplain = request.wordsToExplain,
        lemma = null,
    )

    constructor(input: WordExplanationInput) : this(
        selectedText = input.sourceWord,
        context = input.context,
        selectionLocationUTF16 = input.selectionLocationUTF16,
        selectionLengthUTF16 = input.selectionLengthUTF16,
        sourceLanguage = SourceLanguage.canonical(input.sourceLanguage),
        targetLanguage = input.targetLanguage,
        wordsToExplain = null,
        lemma = input.lemma,
    )

    /** The server's own checks, run first so an invalid request never leaves the device. `kind` is `context` or `word`. */
    @Throws(ContextAnalysisException::class)
    fun validate(kind: String) {
        if (sourceLanguage !in SourceLanguage.supportedCodes || targetLanguage != TARGET_LANGUAGE) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_LANGUAGE)
        }
        validateSize(kind)
        validateSelection()
        validateKind(kind)
    }

    private fun validateSize(kind: String) {
        val selectionLimit = if (kind == KIND_CONTEXT && wordsToExplain?.isEmpty() == true) {
            ContextAnalysisLimits.MAXIMUM_SENTENCE_UTF16
        } else {
            ContextAnalysisLimits.MAXIMUM_SELECTION_UTF16
        }
        val fits = SwiftText.trimWhitespaceAndNewlines(selectedText).isNotEmpty() && selectedText.length <= selectionLimit &&
            context.isNotEmpty() && context.length <= ContextAnalysisLimits.MAXIMUM_CONTEXT_UTF16
        if (!fits) throw ContextAnalysisException(ContextAnalysisError.INPUT_TOO_LARGE)
    }

    private fun validateSelection() {
        val inRange = selectionLocationUTF16 >= 0 && selectionLengthUTF16 == selectedText.length &&
            selectionLocationUTF16 <= context.length && selectionLengthUTF16 <= context.length - selectionLocationUTF16
        if (!inRange || context.substring(selectionLocationUTF16, selectionLocationUTF16 + selectionLengthUTF16) != selectedText) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
        }
    }

    private fun validateKind(kind: String) {
        val valid = when (kind) {
            KIND_WORD -> lemma?.let {
                SwiftText.trimWhitespaceAndNewlines(it).isNotEmpty() && it.length <= MAXIMUM_LEMMA_UTF16
            } == true
            KIND_CONTEXT -> wordsToExplain != null && wordsToExplain.size <= MAXIMUM_WORDS
            else -> false
        }
        if (!valid) throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
    }

    companion object {
        const val KIND_CONTEXT = "context"
        const val KIND_WORD = "word"
        const val TARGET_LANGUAGE = "ru"
        private const val MAXIMUM_LEMMA_UTF16 = 256
        private const val MAXIMUM_WORDS = 128
    }
}

/** Body of `v1/listening-choices`. The field set is the contract: the server rejects any other field. */
@Serializable
data class ListeningPayload(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    val phrase: String,
    @SerialName("dictionary_translation") val dictionaryTranslation: String,
    @SerialName("source_language") val sourceLanguage: String,
    @SerialName("target_language") val targetLanguage: String,
) {
    constructor(input: ListeningInput) : this(
        phrase = input.phrase,
        dictionaryTranslation = input.dictionaryTranslation,
        sourceLanguage = SourceLanguage.canonical(input.sourceLanguage),
        targetLanguage = input.targetLanguage,
    )

    /** Only these language pairs are served; others keep the offline choices. */
    val isSupported: Boolean
        get() = sourceLanguage in SourceLanguage.supportedCodes && targetLanguage == TranslationPayload.TARGET_LANGUAGE

    @Throws(ContextAnalysisException::class)
    fun validate() {
        if (!isSupported) throw ContextAnalysisException(ContextAnalysisError.INVALID_LANGUAGE)
        if (SwiftText.trimWhitespaceAndNewlines(phrase).isEmpty() ||
            SwiftText.trimWhitespaceAndNewlines(dictionaryTranslation).isEmpty()
        ) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
        }
        if (phrase.length > MAXIMUM_PHRASE_UTF16 || dictionaryTranslation.length > MAXIMUM_TRANSLATION_UTF16) {
            throw ContextAnalysisException(ContextAnalysisError.INPUT_TOO_LARGE)
        }
    }

    companion object {
        const val MAXIMUM_PHRASE_UTF16 = ContextAnalysisLimits.MAXIMUM_SENTENCE_UTF16
        const val MAXIMUM_TRANSLATION_UTF16 = 4_000
    }
}

/** Body of `v1/page-translations` (`docs/PARALLEL_TEXT.md` §6): exactly these fields. */
@Serializable
data class PageTranslationPayload(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    val sentences: List<String>,
    @SerialName("source_language") val sourceLanguage: String,
    @SerialName("target_language") val targetLanguage: String,
) {
    constructor(request: PageTranslationRequest) : this(
        sentences = request.sentences,
        sourceLanguage = SourceLanguage.canonical(request.sourceLanguage),
        targetLanguage = request.targetLanguage,
    )

    /** What the server would refuse is not sent: a wrong language, a page that is empty or does not fit one request. */
    @Throws(ContextAnalysisException::class)
    fun validate() {
        if (sourceLanguage !in SourceLanguage.supportedCodes || targetLanguage != TranslationPayload.TARGET_LANGUAGE) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_LANGUAGE)
        }
        if (sentences.isEmpty() || sentences.any { it.isBlank() }) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
        }
        if (!PageTranslationLimits.fit(sentences)) throw ContextAnalysisException(ContextAnalysisError.INPUT_TOO_LARGE)
    }
}

/**
 * Body of `v1/sentence-questions` (`docs/PARALLEL_TEXT.md` §4): exactly these fields, `selected_text` and `question`
 * sent as `null` when absent.
 */
@Serializable
data class SentenceQuestionPayload(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    val sentence: String,
    @SerialName("selected_text") val selectedText: String?,
    @SerialName("question_kind") val questionKind: String,
    val question: String?,
    @SerialName("source_language") val sourceLanguage: String,
    @SerialName("target_language") val targetLanguage: String,
) {
    constructor(request: SentenceQuestionRequest) : this(
        sentence = request.sentence,
        selectedText = request.selectedText,
        questionKind = request.kind.rawValue,
        question = request.question,
        sourceLanguage = SourceLanguage.canonical(request.sourceLanguage),
        targetLanguage = request.targetLanguage,
    )

    /** The server's own rules, run first so an invalid question never leaves the device. */
    @Throws(ContextAnalysisException::class)
    fun validate() {
        if (sourceLanguage !in SourceLanguage.supportedCodes || targetLanguage != TranslationPayload.TARGET_LANGUAGE) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_LANGUAGE)
        }
        if (SwiftText.trimWhitespaceAndNewlines(sentence).isEmpty()) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
        }
        if (sentence.length > SentenceQuestionLimits.MAXIMUM_SENTENCE_UTF16) {
            throw ContextAnalysisException(ContextAnalysisError.INPUT_TOO_LARGE)
        }
        val kind = SentenceQuestionKind.entries.firstOrNull { it.rawValue == questionKind }
            ?: throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
        validateSelection(kind)
        validateQuestion(kind)
    }

    private fun validateSelection(kind: SentenceQuestionKind) {
        val selected = selectedText
        if (selected == null) {
            if (kind.needsSelection) throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
            return
        }
        val valid = selected.isNotEmpty() && selected.length <= SentenceQuestionLimits.MAXIMUM_SELECTION_UTF16 &&
            sentence.contains(selected)
        if (!valid) throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
    }

    private fun validateQuestion(kind: SentenceQuestionKind) {
        val value = question
        if (kind == SentenceQuestionKind.CUSTOM) {
            if (value == null || SwiftText.trimWhitespaceAndNewlines(value).isEmpty()) {
                throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
            }
            if (value.length > SentenceQuestionLimits.MAXIMUM_QUESTION_UTF16) {
                throw ContextAnalysisException(ContextAnalysisError.INPUT_TOO_LARGE)
            }
        } else if (value != null) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_CONTEXT)
        }
    }
}
