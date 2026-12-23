package com.rubleuskia.foreignlanguagelearner.core.context

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.UUID

class ContextAnalysisRequestTests {
    private val subject = ContextAnalysisSubject.DictionaryEntry(
        UUID.fromString("00000000-0000-0000-0000-000000000001"),
    )

    @Test
    fun testBuildSelectsSecondRepeatedOccurrenceByExactUTF16Range() {
        val text = "Zamek i zamek."
        val request = build(text, "zamek", Utf16Range(8, 5))

        assertEquals("zamek", request.selectedText)
        assertEquals(text, request.contextFragment)
        assertEquals(8, request.selectionLocationUTF16)
        assertFalse(request.contextWasReduced)
    }

    @Test
    fun testGoldenSelectionOffsetsDescribeExpectedOccurrences() {
        val jacket = build("Zepsuł się zamek w kurtce.", "zamek", Utf16Range(11, 5))
        val castle = build("Ten zamek stoi na wzgórzu.", "zamek", Utf16Range(4, 5))

        assertEquals("zamek", jacket.selectedText)
        assertEquals("zamek", castle.selectedText)
    }

    @TestFactory
    fun testRejectsMissingNegativeNotFoundAndOverflowingRanges(): List<DynamicTest> {
        val name = "testRejectsMissingNegativeNotFoundAndOverflowingRanges"
        return TestCases.named(
            name,
            "missing context" to {
                assertEquals(
                    ContextAnalysisError.INVALID_CONTEXT,
                    assertThrows(ContextAnalysisException::class.java) { build(null, "a") }.error,
                )
            },
        ) + invalidCases(
            name,
            Triple("abc", "a", Utf16Range(-1, 1)),
            Triple("abc", "a", Utf16Range(Utf16Range.NOT_FOUND, 1)),
            Triple("abc", "a", Utf16Range(2, 2)),
            Triple("abc", "a", Utf16Range(Int.MAX_VALUE - 1, 4)),
            Triple("abc", "", Utf16Range(0, 0)),
        )
    }

    @TestFactory
    fun testRejectsRangesInsideSurrogateCombiningAndZWJGraphemes(): List<DynamicTest> {
        val family = "👨‍👩‍👧‍👦"
        return invalidCases(
            "testRejectsRangesInsideSurrogateCombiningAndZWJGraphemes",
            Triple("A😀B", "😀", Utf16Range(1, 1)),
            Triple("Ae\u0301B", "e", Utf16Range(1, 1)),
            Triple("A${family}B", family, Utf16Range(1, 2)),
        )
    }

    @Test
    fun testAcceptsWholeComposedCharacterAndPreservesExactWhitespace() {
        val selected = "e\u0301"
        val text = "  A $selected  B\nC  "
        val range = checkNotNull(Utf16Range.of(text, selected))
        val request = build(text, selected, range)

        assertEquals(text, request.contextFragment)
        assertEquals(selected, request.selectedText)
        assertEquals(
            selected,
            Utf16Range(request.selectionLocationUTF16, request.selectionLengthUTF16).substring(request.contextFragment),
        )
    }

    @Test
    fun testNormalizationAllowsWhitespaceOnlyDifferencesButNotCaseOrDiacriticFolding() {
        build("dzień   dobry", "dzień dobry", Utf16Range(0, 13))
        assertInvalid("Żółć", "żółć", Utf16Range(0, 4))
        assertInvalid("zółć", "żółć", Utf16Range(0, 4))
    }

    @Test
    fun testPreservesNewlinesAbbreviationsAndMultipleSentences() {
        val text = "Dr Kowalski wyszedł.\nPotem wrócił! Czy został?"
        val range = checkNotNull(Utf16Range.of(text, "wrócił"))
        val request = build(text, "wrócił", range)

        assertEquals(text, request.contextFragment)
        assertEquals(range.location, request.selectionLocationUTF16)
    }

    @Test
    fun testSelectionBoundaryAllows256AndRejects257UTF16Units() {
        val allowed = "a".repeat(256)
        build(allowed, allowed, Utf16Range(0, 256))
        val rejected = "a".repeat(257)
        val error = assertThrows(ContextAnalysisException::class.java) { build(rejected, rejected, Utf16Range(0, 257)) }
        assertEquals(ContextAnalysisError.INPUT_TOO_LARGE, error.error)
    }

    @Test
    fun testContextBoundaryKeeps1400AndReduces1401AroundSelection() {
        val exact = "a".repeat(697) + "zamek" + "b".repeat(698)
        val exactRequest = build(exact, "zamek", Utf16Range(697, 5))
        assertEquals(1_400, exactRequest.contextFragment.length)
        assertFalse(exactRequest.contextWasReduced)

        val long = "a".repeat(698) + "zamek" + "b".repeat(698)
        val reduced = build(long, "zamek", Utf16Range(698, 5))
        assertEquals(1_400, reduced.contextFragment.length)
        assertEquals(697, reduced.selectionLocationUTF16)
        assertTrue(reduced.contextWasReduced)
        assertEquals(
            "zamek",
            Utf16Range(reduced.selectionLocationUTF16, reduced.selectionLengthUTF16).substring(reduced.contextFragment),
        )
    }

    @Test
    fun testShortSideTransfersUnusedBudgetToOtherSide() {
        val text = "x" + "zamek" + "b".repeat(2_000)
        val request = build(text, "zamek", Utf16Range(1, 5))

        assertEquals('x', request.contextFragment.first())
        assertEquals(1, request.selectionLocationUTF16)
        assertEquals(1_400, request.contextFragment.length)
    }

    @Test
    fun testReductionRoundsInwardAtCharacterBoundaries() {
        val cluster = "👨‍👩‍👧‍👦"
        val text = cluster.repeat(100) + "zamek" + cluster.repeat(100)
        val range = checkNotNull(Utf16Range.of(text, "zamek"))
        val request = build(text, "zamek", range)

        assertTrue(request.contextFragment.length <= 1_400)
        val selection = Utf16Range(request.selectionLocationUTF16, request.selectionLengthUTF16)
        assertEquals("zamek", selection.substring(request.contextFragment))
        assertTrue(selection.isValidIn(request.contextFragment))
        assertEquals(0, (request.contextFragment.length - 5) % cluster.length, "Only whole clusters are kept")
    }

    @Test
    fun testExplicitRetryReductionUses700AndPreservesIdentity() {
        val text = "a".repeat(700) + "zamek" + "b".repeat(700)
        val request = build(text, "zamek", Utf16Range(700, 5))
        val reduced = ContextAnalysisRequestBuilder.reducing(request)

        assertTrue(reduced.contextFragment.length <= 700)
        assertEquals(request.requestID, reduced.requestID)
        assertEquals(request.subject, reduced.subject)
        assertEquals(request.revision, reduced.revision)
        assertTrue(reduced.contextWasReduced)
        assertEquals(
            "zamek",
            Utf16Range(reduced.selectionLocationUTF16, reduced.selectionLengthUTF16).substring(reduced.contextFragment),
        )
    }

    @Test
    fun testRejectsEmptyLanguageCodes() {
        val error = assertThrows(
            ContextAnalysisException::class.java,
        ) { build("zamek", "zamek", Utf16Range(0, 5), sourceLanguage = "") }
        assertEquals(ContextAnalysisError.INVALID_LANGUAGE, error.error)
    }

    @Test
    fun testTranslationOnlyRequestsAllowWholeSentencesAndExplainNoWords() {
        val sentence = "a".repeat(1_000)
        val request = build(SelectionContext(sentence, Utf16Range(0, 1_000)), sentence, translationOnly = true)
        assertTrue(request.wordsToExplain.isEmpty())
        assertEquals(ContextAnalysisLimits.MAXIMUM_SENTENCE_TRANSLATION_UTF16, request.maximumTranslationUTF16)
        val phrase = build("Stary zamek i dom.", "zamek i dom", Utf16Range(6, 11))
        assertEquals(listOf("zamek", "dom"), phrase.wordsToExplain)
        assertEquals(ContextAnalysisLimits.MAXIMUM_DIRECT_TRANSLATION_UTF16, phrase.maximumTranslationUTF16)
    }

    private fun build(text: String, expected: String, range: Utf16Range, sourceLanguage: String = "pl"): ContextAnalysisRequest =
        build(SelectionContext(text, range), expected, sourceLanguage)

    private fun build(
        context: SelectionContext?,
        expected: String,
        sourceLanguage: String = "pl",
        translationOnly: Boolean = false,
    ): ContextAnalysisRequest = ContextAnalysisRequestBuilder.build(
        ContextAnalysisRequestBuilder.Input(
            requestID = UUID.fromString("00000000-0000-0000-0000-000000000002"),
            subject = subject,
            revision = 7,
            expectedSelectedText = expected,
            context = context,
            sourceLanguage = sourceLanguage,
            targetLanguage = "ru",
            translationOnly = translationOnly,
        ),
    )

    private fun invalidCases(name: String, vararg cases: Triple<String, String, Utf16Range>): List<DynamicTest> =
        TestCases.of(name, cases.toList(), label = { "'${it.first}' ${it.third}" }) { (text, expected, range) ->
            assertInvalid(text, expected, range)
        }

    private fun assertInvalid(text: String, expected: String, range: Utf16Range) {
        val error = assertThrows(ContextAnalysisException::class.java, { build(text, expected, range) }, "$text $range")
        assertEquals(ContextAnalysisError.INVALID_CONTEXT, error.error)
    }
}
