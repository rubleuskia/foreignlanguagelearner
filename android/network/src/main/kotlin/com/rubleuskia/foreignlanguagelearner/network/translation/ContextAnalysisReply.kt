package com.rubleuskia.foreignlanguagelearner.network.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisDiagnostics
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisLimits
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Turns a validated context-analysis result into the phrase translation and the word breakdown saved with a dictionary entry. */
object ContextAnalysisReply {
    @Serializable
    data class Word(
        @SerialName("source_word") val sourceWord: String,
        val lemma: String,
        val meaning: String,
    )

    /** The `result` of `v1/context-analyses`. */
    @Serializable
    data class Value(
        @SerialName("phrase_translation") val phraseTranslation: String,
        @SerialName("word_explanations") val wordExplanations: List<Word>,
    )

    private const val LINE_SEPARATOR = "\n\n"
    private const val PART_SEPARATOR = " — "

    @Throws(ContextAnalysisException::class)
    fun result(
        translation: String,
        rows: List<Word>,
        request: ContextAnalysisRequest,
        requestID: String?,
    ): ContextualPhraseResult {
        val direct = SwiftText.trimWhitespaceAndNewlines(translation)
        val words = rows.map {
            Word(
                SwiftText.trimWhitespaceAndNewlines(it.sourceWord),
                SwiftText.trimWhitespaceAndNewlines(it.lemma),
                SwiftText.trimWhitespaceAndNewlines(it.meaning),
            )
        }
        val valid = direct.isNotEmpty() && direct.length <= request.maximumTranslationUTF16 &&
            words.map { it.sourceWord } == request.wordsToExplain &&
            words.all { it.lemma.isNotEmpty() && it.meaning.isNotEmpty() }
        if (!valid) throw ContextAnalysisException(ContextAnalysisError.INVALID_OUTPUT)
        val explanation = words.joinToString(LINE_SEPARATOR) {
            it.sourceWord + PART_SEPARATOR + it.lemma + PART_SEPARATOR + it.meaning
        }
        if (explanation.length > ContextAnalysisLimits.MAXIMUM_CONTEXT_EXPLANATION_UTF16) {
            throw ContextAnalysisException(ContextAnalysisError.INVALID_OUTPUT)
        }
        return ContextualPhraseResult(direct, explanation, ContextAnalysisDiagnostics(requestID))
    }
}
