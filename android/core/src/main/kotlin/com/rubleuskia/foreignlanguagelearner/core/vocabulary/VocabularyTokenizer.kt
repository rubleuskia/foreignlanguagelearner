package com.rubleuskia.foreignlanguagelearner.core.vocabulary

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import kotlinx.coroutines.CancellationException
import java.util.Locale

data class VocabularyOccurrence(val normalizedForm: String, val rangeUTF16: Utf16Range)

class ReadingVocabularyException(val error: ReadingVocabularyError) :
    Exception(error.message),
    LocalizableFailure {
    override val text = LocalizableMessage(error.message)
}

enum class ReadingVocabularyError(val message: String) {
    INVALID_LANGUAGE("Enter a valid source language tag."),
    NOT_READY("Reading vocabulary is still updating. Retry when it is ready."),
    CHANGED("The text or known words changed. Review the completion again."),
    MISSING_ITEM("This book or chapter is no longer available."),
}

/**
 * Tokenizer v1, shared with iOS: the words of a text as UTF-16 ranges and their normalized forms.
 * Long texts honour coroutine cancellation through thread interruption (`runInterruptible`).
 */
object VocabularyTokenizer {
    const val VERSION = 1
    private val expression = Regex("""\p{L}[\p{L}\p{M}]*(?:['’]\p{L}[\p{L}\p{M}]*)*""")
    private val languagePattern = Regex("[a-z]{2,8}(?:-[a-z0-9]{1,8})*")
    private const val MAXIMUM_LANGUAGE_LENGTH = 64
    private const val CANCELLATION_CHECK_INTERVAL = 1024

    fun language(input: String): String {
        val value = SwiftText.trimWhitespaceAndNewlines(input).replace("_", "-").lowercase(Locale.ROOT)
        if (value.length > MAXIMUM_LANGUAGE_LENGTH || !languagePattern.matches(value)) {
            throw ReadingVocabularyException(ReadingVocabularyError.INVALID_LANGUAGE)
        }
        return value
    }

    fun groupLanguage(input: String): String = SourceLanguage.canonical(language(input))

    fun normalized(text: String): String =
        SwiftText.nfc(SwiftText.nfc(text).replace("’", "'").lowercase(Locale.ROOT))

    fun occurrences(text: String): List<VocabularyOccurrence> {
        val output = mutableListOf<VocabularyOccurrence>()
        forEachMatch(text) { range -> output.add(VocabularyOccurrence(normalized(range.substring(text)), range)) }
        return output
    }

    fun textIndex(text: String): VocabularyTextIndex {
        val ids = HashMap<String, Int>()
        val forms = mutableListOf<String>()
        val positions = mutableListOf<VocabularyTextIndex.Position>()
        forEachMatch(text) { range ->
            val form = normalized(range.substring(text))
            val id = ids.getOrPut(form) {
                forms.add(form)
                forms.size - 1
            }
            positions.add(VocabularyTextIndex.Position(start = range.location, length = range.length, formID = id))
        }
        return VocabularyTextIndex(forms = forms, positions = positions, utf16Length = text.length)
    }

    fun forms(text: String): Set<String> {
        val output = HashSet<String>()
        forEachMatch(text) { range -> output.add(normalized(range.substring(text))) }
        return output
    }

    private inline fun forEachMatch(text: String, action: (Utf16Range) -> Unit) {
        var count = 0
        for (match in expression.findAll(text)) {
            if (count % CANCELLATION_CHECK_INTERVAL == 0 && Thread.currentThread().isInterrupted) {
                throw CancellationException("Tokenization was cancelled.")
            }
            count += 1
            action(Utf16Range(match.range.first, match.range.last - match.range.first + 1))
        }
    }
}
