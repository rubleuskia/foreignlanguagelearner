package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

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

    @TestFactory
    fun testRejectsMissingDuplicateAndEmptyChoices() = TestCases.of(
        "testRejectsMissingDuplicateAndEmptyChoices",
        listOf(
            ListeningChoices("да", listOf("нет")),
            ListeningChoices("да", listOf(" Да ", "нет", "возможно", "позже")),
            ListeningChoices("да", listOf("", "нет", "возможно", "позже")),
            ListeningChoices("żółć", listOf("ZÓŁĆ", "нет", "возможно", "позже")),
        ),
        label = { "${it.correct}: ${it.distractors}" },
    ) { choices ->
        assertThrows(ContextAnalysisException::class.java) { choices.validated() }
    }
}
