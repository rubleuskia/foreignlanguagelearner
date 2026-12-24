package com.rubleuskia.foreignlanguagelearner.core.vocabulary

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportPreview
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferDocument
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryTransferService
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.array
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.obj
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.replacing
import com.rubleuskia.foreignlanguagelearner.core.dictionary.JsonMutation.with
import com.rubleuskia.foreignlanguagelearner.core.dictionary.ReadingVocabularyKey
import com.rubleuskia.foreignlanguagelearner.core.dictionary.ReadingWordGroup
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.fail
import java.time.Instant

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

    @TestFactory
    fun testSixLanguageFormsKeepApostrophesAccentsAndUTF16Ranges(): List<DynamicTest> {
        val name = "testSixLanguageFormsKeepApostrophesAccentsAndUTF16Ranges"
        return TestCases.of(
            name,
            listOf("don't re-enter", "l’homme été", "niño corazón", "Straße süß", "l'amico città", "zażółć gęślą"),
        ) { text ->
            val occurrences = VocabularyTokenizer.occurrences(text)
            assertFalse(occurrences.isEmpty())
            for (token in occurrences) {
                assertEquals(VocabularyTokenizer.normalized(token.rangeUTF16.substring(text)), token.normalizedForm)
            }
            assertEquals(VocabularyTokenizer.forms(text), VocabularyTokenizer.forms(SwiftText.nfd(text)))
        } + TestCases.named(
            name,
            "curly apostrophe folds to the straight one" to {
                assertEquals(setOf("l'homme"), VocabularyTokenizer.forms("l’homme l'homme"))
            },
            "straight apostrophe is kept" to { assertEquals(setOf("l'amico"), VocabularyTokenizer.forms("l'amico")) },
        )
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
        assertEquals(listOf("en", "fr", "pl", "aa", "zz"), groups.map { it.code })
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

/** The reading-vocabulary half of the dictionary backup, without the SwiftData store the iOS tests commit to. */
class ReadingVocabularyBackupTests {
    private fun word(
        language: String,
        form: String,
        seconds: Long = 0,
    ): DictionaryTransferDocument.ReadingVocabulary.Word =
        DictionaryTransferDocument.ReadingVocabulary.Word(language, form, Instant.ofEpochSecond(seconds))

    @TestFactory
    fun testBackupRoundTripUnionAndTranslationsOnly(): List<DynamicTest> {
        val first = word("pl", "kot", seconds = 10)
        val data = DictionaryTransferService.export(emptyList(), includeContext = true, readingWords = listOf(first))
        val document = DictionaryTransferService.decode(data)
        assertEquals(3, document.schemaVersion)
        val kot = ReadingVocabularyKey.of("pl", "kot")
        val local = mapOf(
            kot to Instant.ofEpochSecond(20),
            ReadingVocabularyKey.of("en", "cat") to Instant.ofEpochSecond(30),
        )
        val name = "testBackupRoundTripUnionAndTranslationsOnly"
        return TestCases.of(name, DictionaryImportMode.entries) { mode ->
            val preview = DictionaryTransferService.preview(document, mode, emptyList(), existingVocabulary = local)
            val plan = DictionaryTransferService.plan(
                preview,
                emptyList(),
                localWords = local,
                persistedWordKeys = local.keys,
            )
            assertTrue(plan.wordAdditions.isEmpty(), mode.name)
            if (mode == DictionaryImportMode.TRANSLATIONS) {
                assertTrue(plan.wordDateUpdates.isEmpty(), mode.name)
                assertEquals(0, preview.vocabularyAdditions)
            } else {
                assertEquals(mapOf(kot to Instant.ofEpochSecond(10)), plan.wordDateUpdates, mode.name)
                assertEquals(0, preview.vocabularyAdditions)
                assertEquals(1, preview.vocabularyDuplicates)
            }
        } + TestCases.named(
            name,
            "restore into an empty vocabulary adds the word" to {
                val fresh = DictionaryTransferService.preview(
                    document,
                    DictionaryImportMode.RESTORE,
                    emptyList(),
                    existingVocabulary = emptyMap(),
                )
                assertEquals(1, fresh.vocabularyAdditions)
                val plan = DictionaryTransferService.plan(fresh, emptyList())
                assertEquals(mapOf(ReadingWordGroup("pl", Instant.ofEpochSecond(10)) to setOf("kot")), plan.wordAdditions)
                assertTrue(plan.inserted.isEmpty())
            },
        )
    }

    @TestFactory
    fun testBackupValidationAndLegacyCompatibility(): List<DynamicTest> {
        val data = DictionaryTransferService.export(
            emptyList(),
            includeContext = true,
            readingWords = listOf(word("pl", "kot")),
        )
        val original = JsonMutation.parse(data)
        val name = "testBackupValidationAndLegacyCompatibility"
        val rejected = TestCases.of(name, listOf("duplicate", "uppercase", "version", "missing", "language")) { field ->
            var vocabulary = original.obj("readingVocabulary")
            val words = vocabulary.array("words")
            val firstWord = words[0].jsonObject
            vocabulary = when (field) {
                "duplicate" -> vocabulary.with("words", JsonArray(words + words))
                "uppercase" -> vocabulary.with("words", words.replacing(0, firstWord.with("normalizedForm", JsonPrimitive("KOT"))))
                "version" -> vocabulary.with("tokenizerVersion", JsonPrimitive(2))
                "language" -> vocabulary.with("words", words.replacing(0, firstWord.with("languageCode", JsonPrimitive("PL"))))
                else -> vocabulary
            }
            val root = original.with("readingVocabulary", if (field == "missing") null else vocabulary)
            assertThrows(
                DictionaryTransferException::class.java,
                { DictionaryTransferService.decode(JsonMutation.bytes(root)) },
                field,
            )
        }
        val pies = mapOf(ReadingVocabularyKey.of("pl", "pies") to Instant.ofEpochSecond(5))
        val legacy = TestCases.of(name, listOf(1, 2), label = { "v$it" }) { version ->
            val root = original.with("schemaVersion", JsonPrimitive(version)).with("readingVocabulary", null)
            val document = DictionaryTransferService.decode(JsonMutation.bytes(root))
            val preview = DictionaryImportPreview(document, DictionaryImportMode.RESTORE, 0, 0, 0, 0, 0)
            val plan = DictionaryTransferService.plan(
                preview,
                emptyList(),
                localWords = pies,
                persistedWordKeys = pies.keys,
            )
            assertTrue(plan.wordAdditions.isEmpty() && plan.wordDateUpdates.isEmpty(), "v$version")
        }
        val v2WithVocabulary = TestCases.named(
            name,
            "v2 must not carry reading vocabulary" to {
                val v2 = original.with("schemaVersion", JsonPrimitive(2))
                assertThrows(
                    DictionaryTransferException::class.java,
                ) { DictionaryTransferService.decode(JsonMutation.bytes(v2)) }
            },
        )
        return rejected + legacy + v2WithVocabulary
    }

    @Test
    fun testChangedVocabularyAbortsThePlannedImport() {
        val data = DictionaryTransferService.export(
            emptyList(),
            includeContext = true,
            readingWords = listOf(word("pl", "kot")),
        )
        val document = DictionaryTransferService.decode(data)
        val preview = DictionaryTransferService.preview(
            document,
            DictionaryImportMode.MERGE,
            emptyList(),
            existingVocabulary = emptyMap(),
        )
        val changed = mapOf(ReadingVocabularyKey.of("pl", "kot") to Instant.ofEpochSecond(1))
        assertThrows(
            ReadingVocabularyException::class.java,
        ) { DictionaryTransferService.plan(preview, emptyList(), localWords = changed) }
    }
}
