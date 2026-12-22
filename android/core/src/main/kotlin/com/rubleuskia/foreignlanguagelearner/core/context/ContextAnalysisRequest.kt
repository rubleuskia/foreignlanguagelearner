package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

sealed class ContextAnalysisSubject {
    data class DictionaryEntry(val id: UUID) : ContextAnalysisSubject()

    data class Preview(val id: UUID) : ContextAnalysisSubject()
}

data class ContextAnalysisRequest(
    val requestID: UUID,
    val subject: ContextAnalysisSubject,
    val revision: Int,
    val selectedText: String,
    val contextFragment: String,
    val selectionLocationUTF16: Int,
    val selectionLengthUTF16: Int,
    val contextWasReduced: Boolean,
    val sourceLanguage: String,
    val targetLanguage: String,
    val translationOnly: Boolean = false,
) {
    val wordsToExplain: List<String>
        get() = if (translationOnly) emptyList() else ContextAnalysisWords.wordsToExplain(selectedText, sourceLanguage)

    val maximumTranslationUTF16: Int
        get() = if (translationOnly) {
            ContextAnalysisLimits.MAXIMUM_SENTENCE_TRANSLATION_UTF16
        } else {
            ContextAnalysisLimits.MAXIMUM_DIRECT_TRANSLATION_UTF16
        }
}

data class ContextualPhraseResult(
    val directTranslation: String,
    val contextExplanation: String,
    val diagnostics: ContextAnalysisDiagnostics? = null,
)

/** The backend's request ID, for matching a result with server logs. */
data class ContextAnalysisDiagnostics(val providerRequestID: String?)

enum class ContextAnalysisStatus(val rawValue: String) {
    IDLE("idle"),
    QUEUED("queued"),
    ANALYZING("analyzing"),
    READY("ready"),
    UNAVAILABLE("unavailable"),
    FAILED("failed"),
}

object ContextAnalysisLimits {
    const val MAXIMUM_SELECTION_UTF16 = 256
    const val MAXIMUM_SENTENCE_UTF16 = 1_400
    const val MAXIMUM_SENTENCE_TRANSLATION_UTF16 = 2_800
    const val MAXIMUM_CONTEXT_UTF16 = 1_400
    const val RETRY_CONTEXT_UTF16 = 700
    const val MAXIMUM_DIRECT_TRANSLATION_UTF16 = 512
    const val MAXIMUM_CONTEXT_EXPLANATION_UTF16 = 2_000
}

object ContextAnalysisText {
    fun normalized(text: String): String = SwiftText.collapseWhitespace(text)
}

/** Filter function words by language, never by token length: short content words still matter. */
object ContextAnalysisWords {
    fun wordsToExplain(text: String, language: String): List<String> {
        val code = language.lowercase(Locale.ROOT).split('-', '_').firstOrNull { it.isNotEmpty() } ?: language
        val excluded = functionWords[code] ?: emptySet()
        return SwiftText.splitOnWhitespace(text).filter { word ->
            val normalized = trimPunctuation(Normalizer.normalize(word, Normalizer.Form.NFC)).lowercase(Locale.ROOT)
            normalized.isNotEmpty() && normalized !in excluded
        }
    }

    /** `trimmingCharacters(in: .punctuationCharacters)`: the Unicode P* categories at both ends. */
    private fun trimPunctuation(text: String): String {
        var start = 0
        var end = text.length
        while (start < end) {
            val point = text.codePointAt(start)
            if (!isPunctuation(point)) break
            start += Character.charCount(point)
        }
        while (end > start) {
            val point = text.codePointBefore(end)
            if (!isPunctuation(point)) break
            end -= Character.charCount(point)
        }
        return text.substring(start, end)
    }

    private fun isPunctuation(point: Int): Boolean = when (Character.getType(point)) {
        Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(),
        Character.END_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt(),
        -> true
        else -> false
    }

    private val functionWords: Map<String, Set<String>> = mapOf(
        "pl" to setOf(
            "a", "aby", "acz", "aczkolwiek", "ale", "albo", "ani", "aż", "bez", "bo", "bowiem",
            "by", "chociaż", "choć", "czy", "czyli", "dla", "do", "gdy", "gdyby", "gdyż", "i",
            "iż", "jak", "jakby", "jeśli", "jeżeli", "ku", "lecz", "lub", "mimo", "między",
            "na", "nad", "o", "obok", "od", "oraz", "oto", "pod", "podczas", "po", "pomimo",
            "ponad", "ponieważ", "poprzez", "poza", "pred", "przed", "przez", "przy", "się",
            "u", "w", "we", "według", "więc", "wobec", "wśród", "z", "za", "zamiast", "ze", "że", "żeby",
        ),
        "en" to setOf(
            "a", "an", "and", "as", "at", "but", "by", "for", "from", "if", "in", "into",
            "nor", "of", "on", "or", "the", "to", "with", "without",
        ),
        "de" to setOf(
            "aber", "als", "am", "an", "auf", "aus", "bei", "das", "der", "die", "ein", "eine",
            "für", "im", "in", "mit", "nach", "oder", "ohne", "und", "von", "vor", "zu", "zum", "zur",
        ),
        "fr" to setOf(
            "à", "au", "aux", "avec", "car", "dans", "de", "des", "du", "en", "et", "la", "le",
            "les", "mais", "ou", "par", "pour", "sans", "sur", "un", "une",
        ),
        "it" to setOf(
            "a", "al", "alla", "con", "da", "dal", "dalla", "di", "del", "della", "e", "ed", "gli", "i", "il", "in",
            "la", "le", "lo", "ma", "o", "per", "su", "un", "una", "uno",
        ),
        "es" to setOf(
            "a", "al", "con", "de", "del", "el", "en", "la", "las", "los", "o", "para", "pero",
            "por", "sin", "un", "una", "y",
        ),
    )
}
