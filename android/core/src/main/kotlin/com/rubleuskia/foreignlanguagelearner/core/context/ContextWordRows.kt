package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import java.util.UUID

data class ContextWordRow(val id: Int, val sourceWord: String, val lemma: String, val meaning: String, val input: WordExplanationInput)

object ContextWordRows {
    private const val SEPARATOR = " — "
    private const val MINIMUM_PARTS = 3

    /** Decode the existing persisted breakdown conservatively. Legacy/free-form results stay readable. */
    fun build(
        explanation: String,
        selectedText: String,
        context: SelectionContext?,
        sourceLanguage: String,
        targetLanguage: String,
    ): List<ContextWordRow>? {
        val phrase = runCatching {
            ContextAnalysisRequestBuilder.build(
                ContextAnalysisRequestBuilder.Input(
                    subject = ContextAnalysisSubject.Preview(UUID.randomUUID()),
                    revision = 0,
                    expectedSelectedText = selectedText,
                    context = context ?: SelectionContext(selectedText, Utf16Range(0, selectedText.length)),
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                ),
            )
        }.getOrNull() ?: return null
        val phraseRange = Utf16Range(phrase.selectionLocationUTF16, phrase.selectionLengthUTF16)
        if (!phraseRange.isValidIn(phrase.contextFragment)) return null
        val words = wordRanges(phrase.contextFragment, phraseRange).filter {
            ContextAnalysisWords.wordsToExplain(it.substring(phrase.contextFragment), sourceLanguage).isNotEmpty()
        }
        val lines = explanation.split("\n").filter { SwiftText.trimWhitespace(it).isNotEmpty() }
        if (words.size != lines.size || words.isEmpty()) return null
        val rows = ArrayList<ContextWordRow>()
        for ((index, pair) in words.zip(lines).withIndex()) {
            val (range, line) = pair
            val word = range.substring(phrase.contextFragment)
            val parts = line.split(SEPARATOR)
            if (parts.size < MINIMUM_PARTS || parts[0] != word || parts[1].isEmpty()) return null
            val meaning = parts.drop(2).joinToString(SEPARATOR)
            if (meaning.isEmpty()) return null
            rows.add(
                ContextWordRow(
                    id = index,
                    sourceWord = parts[0],
                    lemma = parts[1],
                    meaning = meaning,
                    input = WordExplanationInput(
                        sourceWord = parts[0],
                        lemma = parts[1],
                        context = phrase.contextFragment,
                        selectionLocationUTF16 = range.location,
                        selectionLengthUTF16 = range.length,
                        sourceLanguage = sourceLanguage,
                        targetLanguage = targetLanguage,
                    ),
                ),
            )
        }
        return rows
    }

    /** The whitespace-separated words inside `range`, each with its own UTF-16 range in `text`. */
    private fun wordRanges(text: String, range: Utf16Range): List<Utf16Range> {
        val result = ArrayList<Utf16Range>()
        var index = range.location
        var start = -1
        while (index < range.end) {
            val whitespace = SwiftText.isWhitespace(text[index])
            if (whitespace && start >= 0) {
                result.add(Utf16Range(start, index - start))
                start = -1
            } else if (!whitespace && start < 0) {
                start = index
            }
            index += 1
        }
        if (start >= 0) result.add(Utf16Range(start, range.end - start))
        return result
    }
}
