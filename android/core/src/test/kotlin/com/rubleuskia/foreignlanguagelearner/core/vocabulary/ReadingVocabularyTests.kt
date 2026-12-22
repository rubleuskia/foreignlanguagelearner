package com.rubleuskia.foreignlanguagelearner.core.vocabulary

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

class ReadingVocabularyTests {
    @Test
    fun testTokenizerSurfaceFormsUnicodeAndExactUTF16Ranges() {
        val text = "👩🏽‍🚀 KÓT kót kot kota i a w łaska laska 123 abc123 biało-czerwony l’amour l'amour"
        val tokens = VocabularyTokenizer.occurrences(text)
        assertEquals(Utf16Range.of(text, "KÓT"), tokens.first().rangeUTF16)
        assertEquals(tokens[0].normalizedForm, tokens[1].normalizedForm)
        assertEquals(setOf("kot", "kota"), VocabularyTokenizer.forms("Kot kot KOT kota"))
        val forms = tokens.map { it.normalizedForm }.toSet()
        assertTrue(forms.containsAll(listOf("i", "a", "w", "łaska", "laska", "abc", "biało", "czerwony", "l'amour")))
        assertFalse(forms.contains("123"))
        assertEquals(2, tokens.count { it.normalizedForm == "l'amour" })
        assertEquals("pl-pl", VocabularyTokenizer.language(" PL_pl "))
        assertThrows(ReadingVocabularyException::class.java) { VocabularyTokenizer.language("pl--PL") }
    }

    @Test
    fun testLargeTextUsesUniqueSetsAndCancellation() {
        val text = "Kot kota i pies śpi. ".repeat(100_000)
        val forms = VocabularyTokenizer.forms(text)
        assertEquals(5, forms.size)
        runBlocking {
            val task = async(Dispatchers.Default) { runInterruptible { VocabularyTokenizer.occurrences(text) } }
            task.cancel()
            try {
                task.await()
                fail("Cancelled tokenization succeeded")
            } catch (_: CancellationException) {
                // expected
            }
        }
    }

    @Test
    fun testSixLanguageFormsKeepApostrophesAccentsAndUTF16Ranges() {
        for (text in listOf(
            "don't re-enter",
            "l’homme été",
            "niño corazón",
            "Straße süß",
            "l'amico città",
            "zażółć gęślą",
        )) {
            val occurrences = VocabularyTokenizer.occurrences(text)
            assertFalse(occurrences.isEmpty())
            for (token in occurrences) {
                assertEquals(VocabularyTokenizer.normalized(token.rangeUTF16.substring(text)), token.normalizedForm)
            }
            assertEquals(VocabularyTokenizer.forms(text), VocabularyTokenizer.forms(SwiftText.nfd(text)))
        }
        assertEquals(setOf("l'homme"), VocabularyTokenizer.forms("l’homme l'homme"))
        assertEquals(setOf("l'amico"), VocabularyTokenizer.forms("l'amico"))
    }

    @Test
    fun testGroupLanguageCollapsesSupportedRegionalTagsOnly() {
        assertEquals("en", VocabularyTokenizer.groupLanguage("EN_us"))
        assertEquals("pt-br", VocabularyTokenizer.groupLanguage("pt-BR"))
        assertEquals("pl", SourceLanguage.canonical(" PL "))
        assertEquals("zz", SourceLanguage.canonical("zz"))
        assertEquals("not a tag", SourceLanguage.canonical("Not A Tag"))
        assertTrue(SourceLanguage.isSupported("de-AT"))
        assertFalse(SourceLanguage.isSupported("ru"))
    }

    @Test
    fun testFilterGroupsOrderSupportedFirstThenHistoricalAlphabetically() {
        val groups = SourceLanguage.filterGroups(
            bookCodes = listOf("pl", "zz", "en-GB", "aa", "pl"),
            entryCodes = listOf("fr"),
        )
        assertEquals(listOf("en", "pl", "aa", "zz"), groups.map { it.code })
        assertEquals(
            listOf(
                "fr",
            ),
            SourceLanguage.filterGroups(bookCodes = emptyList(), entryCodes = listOf("fr", "")).map {
                it.code
            },
        )
        assertEquals(
            listOf(
                "en",
                "fr",
                "es",
                "de",
                "it",
                "pl",
                "aa",
            ),
            SourceLanguage.groups(listOf("aa", "en-us")).map {
                it.code
            },
        )
    }

    @Test
    fun testResolvedActiveFallsBackToFirstAvailableOrPolish() {
        val available = listOf(SourceLanguage("en"), SourceLanguage("pl"))
        assertEquals("pl", SourceLanguage.resolvedActive("pl-PL", available))
        assertEquals("en", SourceLanguage.resolvedActive("fr", available))
        assertEquals("pl", SourceLanguage.resolvedActive("fr", emptyList()))
        assertEquals("de", SourceLanguage.initialActive(codes = listOf("de-AT"), stored = null, importDefault = "fr"))
        assertEquals("fr", SourceLanguage.initialActive(codes = emptyList(), stored = null, importDefault = "fr"))
        assertEquals("en", SourceLanguage.initialActive(codes = listOf("de"), stored = "en", importDefault = "fr"))
    }

    @Test
    fun testFlagsAndNamesFollowTheInterfaceLanguage() {
        assertEquals("🇬🇧", SourceLanguage("en").flag)
        assertEquals("🌐", SourceLanguage("zz").flag)
        assertEquals("Polish", SourceLanguage.polish.name("en"))
        assertEquals("Польский", SourceLanguage.polish.name("ru"))
        assertEquals("zz", SourceLanguage("zz").name("en"))
    }
}
