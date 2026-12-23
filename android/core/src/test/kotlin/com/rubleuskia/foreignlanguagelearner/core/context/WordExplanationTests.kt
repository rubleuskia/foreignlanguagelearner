package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.io.File

class WordExplanationTests {
    private val result = WordExplanation(
        definition = "Действия, убеждающие поддержать идею.",
        meaningInContext = "Здесь речь о выборах.",
        examples = listOf(
            WordExplanation.Example(
                "Studenci rozpoczęli agitację na rzecz budowy nowej biblioteki na kampusie.",
                "Студенты начали агитацию за строительство новой библиотеки в кампусе.",
            ),
            WordExplanation.Example(
                "Mieszkańcy prowadzili agitację, aby zachęcić sąsiadów do udziału w sprzątaniu parku.",
                "Жители вели агитацию, чтобы привлечь соседей к уборке парка.",
            ),
        ),
    )

    @Test
    fun testRepeatedWordsKeepExactUTF16OccurrenceIncludingEmojiAndStopwords() {
        val text = "📖 zamek i zamek."
        val rows = checkNotNull(
            ContextWordRows.build(
                explanation = "zamek — zamek — замок\n\nzamek. — zamek — молния",
                selectedText = "zamek i zamek.",
                context = SelectionContext(text, Utf16Range(3, 14)),
                sourceLanguage = "pl",
                targetLanguage = "ru",
            ),
        )
        assertEquals(listOf(3, 11), rows.map { it.input.selectionLocationUTF16 })
        assertEquals(listOf(5, 6), rows.map { it.input.selectionLengthUTF16 })
        assertNotEquals(rows[0].input, rows[1].input)
        assertEquals(listOf("замок", "молния"), rows.map { it.meaning })
    }

    @TestFactory
    fun testLegacyOrMismatchedBreakdownsDoNotGuessWordIdentity() = TestCases.of(
        "testLegacyOrMismatchedBreakdownsDoNotGuessWordIdentity",
        listOf("zamek: замок", "other — other — другой", "zamek — zamek — "),
    ) { explanation ->
        assertNull(ContextWordRows.build(explanation, "zamek", null, "pl", "ru"), explanation)
    }

    @Test
    fun testCachePersistsAndSeparatesContextOccurrence(@TempDir directory: File) {
        val input = input()
        val key = WordExplanationRecords.key(input)
        val file = File(directory, WordExplanationRecords.FILE_NAME)
        assertTrue(WordExplanationRecords.backupRecords(file).isEmpty())
        val stored = WordExplanationRecords.storing(WordExplanationRecords.backupRecords(file), result, key)
        WordExplanationRecords.restoreRecords(stored, file)
        val restored = WordExplanationRecords.backupRecords(file).first { it.key == key }.value
        assertEquals(result, restored)
        val different = WordExplanationInput(
            sourceWord = "agitację",
            lemma = "agitacja",
            context = "Inny tekst: agitację",
            selectionLocationUTF16 = 12,
            selectionLengthUTF16 = 8,
            sourceLanguage = "pl",
            targetLanguage = "ru",
        )
        assertNotEquals(key, WordExplanationRecords.key(different))
        assertTrue(Regex("[0-9a-f]{64}").matches(key))
    }

    @Test
    fun testInvalidExamplesAreRejected() {
        assertThrows(
            ContextAnalysisException::class.java,
        ) { WordExplanation("Valid", "Valid", emptyList()).validated() }
        assertEquals(result, result.validated())
    }

    @TestFactory
    fun testFunctionWordsAreFilteredByLanguageNotLength() = TestCases.of(
        "testFunctionWordsAreFilteredByLanguageNotLength",
        listOf(
            Triple("Zamek i dom.", "pl", listOf("Zamek", "dom.")),
            Triple("i dom", "en-US", listOf("i", "dom")),
            Triple("“Zamek” — o", "pl", listOf("“Zamek”")),
            Triple("...", "pl", emptyList()),
        ),
        label = { "${it.first} (${it.second})" },
    ) { (text, language, expected) ->
        assertEquals(expected, ContextAnalysisWords.wordsToExplain(text, language))
    }

    private fun input() = WordExplanationInput(
        sourceWord = "agitację",
        lemma = "agitacja",
        context = "Prowadził agitację wyborczą.",
        selectionLocationUTF16 = 10,
        selectionLengthUTF16 = 8,
        sourceLanguage = "pl",
        targetLanguage = "ru",
    )
}
