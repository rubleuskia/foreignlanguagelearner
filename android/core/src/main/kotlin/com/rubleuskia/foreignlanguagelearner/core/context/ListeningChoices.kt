package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import kotlinx.serialization.Serializable

/** A listening exercise's answer and four distractors, as the analysis service returns them. */
@Serializable
data class ListeningChoices(val correct: String, val distractors: List<String>) {
    fun validated(): ListeningChoices {
        val values = (listOf(correct) + distractors).map { SwiftText.trimWhitespaceAndNewlines(it) }
        val normalized = values.map {
            SwiftText.splitOnWhitespaceOrNewlines(
                SwiftText.foldCaseAndDiacritics(it),
            ).joinToString(" ")
        }
        val valid = distractors.size == DISTRACTORS && values.all { it.isNotEmpty() && it.length <= MAXIMUM_LENGTH } &&
            normalized.toSet().size == DISTRACTORS + 1
        if (!valid) throw ContextAnalysisException(ContextAnalysisError.INVALID_OUTPUT)
        return ListeningChoices(correct, values.drop(1))
    }

    companion object {
        const val DISTRACTORS = 4
        private const val MAXIMUM_LENGTH = 4_000
    }
}
