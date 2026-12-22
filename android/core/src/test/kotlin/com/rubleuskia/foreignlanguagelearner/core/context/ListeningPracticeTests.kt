package com.rubleuskia.foreignlanguagelearner.core.context

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ListeningPracticeTests {
    @Test
    fun testDictionaryAnswerPreservesExactTextAndRejectsMatchingDistractor() {
        val answer = "  Он согласился.  "
        val choices =
            ListeningChoices(answer, listOf("Он отказался.", "Он предложил.", "Он признался.", "Он попросил."))
        assertEquals(answer, choices.validated().correct)
        assertEquals(
            listOf("Он отказался.", "Он предложил.", "Он признался.", "Он попросил."),
            choices.validated().distractors,
        )
        assertThrows(ContextAnalysisException::class.java) {
            ListeningChoices(
                answer,
                listOf("Он согласился.", "Он предложил.", "Он признался.", "Он попросил."),
            ).validated()
        }
    }

    @Test
    fun testFoldingKeepsStrokeLettersLikeFoundation() {
        // Foundation's diacritic-insensitive folding leaves "ł" alone, so "zolc" is a distinct choice.
        ListeningChoices("żółć", listOf("zolc", "нет", "возможно", "позже")).validated()
    }

    @Test
    fun testRejectsMissingDuplicateAndEmptyChoices() {
        assertThrows(ContextAnalysisException::class.java) { ListeningChoices("да", listOf("нет")).validated() }
        assertThrows(ContextAnalysisException::class.java) {
            ListeningChoices("да", listOf(" Да ", "нет", "возможно", "позже")).validated()
        }
        assertThrows(ContextAnalysisException::class.java) {
            ListeningChoices("да", listOf("", "нет", "возможно", "позже")).validated()
        }
        assertThrows(ContextAnalysisException::class.java) {
            ListeningChoices("żółć", listOf("ZÓŁĆ", "нет", "возможно", "позже")).validated()
        }
    }
}
