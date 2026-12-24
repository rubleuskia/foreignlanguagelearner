package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftDate
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.util.InMemoryPreferenceStore
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.UUID

/** The pure parts of the iOS `DictionaryFeatureTests`; the SwiftData, translation and backup scenarios live in phase 2 and item 9. */
class DictionaryFeatureTests {
    @Test
    fun testLearningLevelAdjustmentIsBounded() {
        assertEquals(1, LearningLevel.adjusted(1, correct = false))
        assertEquals(2, LearningLevel.adjusted(1, correct = true))
        assertEquals(4, LearningLevel.adjusted(3, correct = true))
        assertEquals(4, LearningLevel.adjusted(4, correct = true))
        assertEquals(3, LearningLevel.adjusted(4, correct = false))
    }

    @Test
    fun testWrongLearningAnswerMovesEntryToEndUntilAnsweredCorrectly() {
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        val initialPresentation = UUID.randomUUID()
        var round = LearningRoundState.start(
            LearningRoundSelection.TEN,
            listOf(first, second),
            presentationID = initialPresentation,
        )

        round = checkNotNull(round.recordAnswer(first, initialPresentation, right = false, nextPresentationID = UUID.randomUUID()))
        assertEquals(listOf(second, first), round.pendingIDs)
        assertEquals(1, round.wrongAttemptCount)

        round = checkNotNull(round.recordAnswer(second, round.currentPresentationID, right = true, nextPresentationID = UUID.randomUUID()))
        round = checkNotNull(round.recordAnswer(first, round.currentPresentationID, right = true, nextPresentationID = UUID.randomUUID()))
        assertTrue(round.isComplete)
        assertEquals(listOf(second, first), round.completedIDs)
        assertTrue(round.hasValidPartition)
    }

    @Test
    fun testPartialSelectionExpandsToUnicodeWordBoundaries() {
        val text = "On powiedział: Zepsuł się zamek 🌍."
        val partial = checkNotNull(Utf16Range.of(text, "epsuł si"))
        val expanded = WordSelectionExpander.expandedRange(text, partial)
        assertEquals("Zepsuł się", expanded.substring(text))
    }

    @Test
    fun testSelectionExpansionPreservesAdjacentPunctuation() {
        val text = "(dzień dobry), świecie!"
        val partial = checkNotNull(Utf16Range.of(text, "zień dobr"))
        val expanded = WordSelectionExpander.expandedRange(text, partial)
        assertEquals("dzień dobry", expanded.substring(text))
    }

    @Test
    fun testContextSentenceExtractionKeepsSelectionInContainingSentence() {
        val text = "Pierwsze zdanie.  Zepsuł się zamek w kurtce! Ostatnie zdanie."
        val selection = checkNotNull(Utf16Range.of(text, "zamek"))
        val sentence = checkNotNull(ContextSentenceExtractor.sentence(text, selection))
        assertEquals("Zepsuł się zamek w kurtce!", sentence.text)
        assertEquals("zamek", sentence.selection.substring(sentence.text))
    }

    @Test
    fun testNewDictionaryEntryUsesBookLanguageAndStartsPendingAtLevelOne() {
        val entry = FakeLearningEntry(
            text = "dzień dobry",
            translationText = null,
            translationStatus = TranslationStatus.PENDING,
            learningLevel = 1,
        )
        assertEquals("pl", entry.sourceLanguageCode)
        assertEquals("ru", entry.targetLanguageCode)
        assertEquals(TranslationStatus.PENDING, entry.translationStatus)
        assertEquals(1, entry.learningLevel)
        assertFalse(entry.isLearningEligible)

        entry.translationText = "добрый день"
        entry.translationStatus = TranslationStatus.READY
        assertTrue(entry.isLearningEligible)
        entry.learningLevel = 4
        assertFalse(entry.isLearningEligible)
    }

    @TestFactory
    fun testSupportedLanguageRegionalGroupingAndHistoricalIdentity(): List<DynamicTest> {
        val name = "testSupportedLanguageRegionalGroupingAndHistoricalIdentity"
        return TestCases.named(
            name,
            "supported codes" to { assertEquals(listOf("en", "fr", "es", "de", "it", "pl"), SourceLanguage.supportedCodes) },
            "pt-BR stays a historical group" to {
                assertFalse(SourceLanguage.isSupported("pt-BR"))
                assertTrue(SourceLanguage.groups(listOf("pt-BR")).any { it.code == "pt-br" })
            },
        ) + TestCases.of(
            name,
            listOf(" EN_us " to "en", "fr-CA" to "fr", "PL_pl" to "pl", "pt-BR" to "pt-br"),
            label = { "'${it.first}' -> ${it.second}" },
        ) { (input, expected) -> assertEquals(expected, SourceLanguage.canonical(input)) }
    }

    @Test
    fun testFilterLanguagesUnionBooksAndEntriesAndSingleLanguageResolvesSelection() {
        val polishOnly = SourceLanguage.filterGroups(bookCodes = listOf("pl", "PL-pl"), entryCodes = listOf("pl"))
        assertEquals(listOf("pl"), polishOnly.map { it.code })
        assertEquals("🇵🇱", polishOnly[0].flag)
        assertEquals("pl", SourceLanguage.resolvedActive("en", polishOnly))
        val books = SourceLanguage.filterGroups(bookCodes = listOf("fr-CA", "pl"), entryCodes = emptyList())
        assertEquals(listOf("fr", "pl"), books.map { it.code })
        assertEquals("pl", SourceLanguage.resolvedActive("pl", books))
        assertEquals(
            listOf("en"),
            SourceLanguage.filterGroups(bookCodes = emptyList(), entryCodes = listOf("en")).map { it.code },
        )
        // IOS1-12: a dictionary imported for a language without a book is still offered in the filter.
        val imported = SourceLanguage.filterGroups(bookCodes = listOf("en", "en"), entryCodes = listOf("pl", "it"))
        assertEquals(listOf("en", "it", "pl"), imported.map { it.code })
        assertEquals("pl", SourceLanguage.resolvedActive("pl", imported))
    }

    @TestFactory
    fun testTwoTenEntryGroupsUsePersistedEntryLanguageAndSeparatePracticePools(): List<DynamicTest> {
        val entries = List(20) { index ->
            FakeLearningEntry(
                text = "same phrase ${index % 10}",
                sourceLanguageCode = if (index < 10) "en-US" else "pl",
                translationText = "перевод",
                levelChangedAt = SwiftDate.DISTANT_PAST,
            )
        }
        val name = "testTwoTenEntryGroupsUsePersistedEntryLanguageAndSeparatePracticePools"
        return TestCases.of(name, listOf("en", "pl")) { language ->
            val scoped = LearningEntries.inLanguage(entries, language)
            assertEquals(10, scoped.size)
            assertEquals(10, LearningRoundPool.entries(scoped).size)
            assertTrue(scoped.all { SourceLanguage.canonical(it.sourceLanguageCode) == language })
        } + TestCases.named(name, "no Italian entries" to { assertTrue(LearningEntries.inLanguage(entries, "it").isEmpty()) })
    }

    @Test
    fun testCheckpointsRemainIndependentAndMixedLegacyDoesNotResume() {
        val preferences = InMemoryPreferenceStore()
        val english = FakeLearningEntry(text = "same", sourceLanguageCode = "en")
        val polish = FakeLearningEntry(text = "same", sourceLanguageCode = "pl")
        fun unfinished(entry: LearningEntry, language: String?): LearningRoundState {
            val round = LearningRoundState.start(
                LearningRoundSelection.FIVE,
                listOf(entry.id),
                sourceLanguage = language,
            )
            return checkNotNull(round.recordAnswer(entry.id, round.currentPresentationID, right = false))
        }
        val enRound = unfinished(english, "en")
        val plRound = unfinished(polish, "pl")
        LearningRoundCheckpoint.save(enRound, preferences = preferences)
        LearningRoundCheckpoint.save(plRound, preferences = preferences)
        val entries = listOf(english, polish)
        assertEquals(enRound, LearningRoundCheckpoint.load("en", entries, preferences))
        assertEquals(plRound, LearningRoundCheckpoint.load("pl", entries, preferences))
        LearningRoundCheckpoint.save(null, language = "en", preferences = preferences)
        assertEquals(plRound, LearningRoundCheckpoint.load("pl", entries, preferences))
        var mixed = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(english.id, polish.id))
        mixed = checkNotNull(mixed.recordAnswer(english.id, mixed.currentPresentationID, right = false))
        preferences.set(LearningRoundCheckpoint.KEY, encode(mixed))
        assertNull(LearningRoundCheckpoint.load("en", entries, preferences))
        assertNotNull(preferences.string(LearningRoundCheckpoint.RECOVERY_KEY))
        assertEquals(1, english.learningLevel)
        val legacy = unfinished(polish, null)
        val legacyData = encode(legacy)
        preferences.set(LearningRoundCheckpoint.KEY, legacyData)
        assertEquals("pl", LearningRoundCheckpoint.peek("pl", entries, preferences)?.sourceLanguage)
        assertTrue(
            legacyData.contentEquals(preferences.bytes(LearningRoundCheckpoint.KEY)),
            "A view query must not mutate preferences",
        )
        assertEquals("pl", LearningRoundCheckpoint.load("pl", entries, preferences)?.sourceLanguage)
        preferences.set(LearningRoundCheckpoint.KEY, "unreadable".toByteArray())
        assertNull(LearningRoundCheckpoint.load("pl", entries, preferences))
        assertNotNull(preferences.string(LearningRoundCheckpoint.RECOVERY_KEY))
    }

    /** R3-AND2-05: a phrase deleted from the dictionary leaves the unfinished round, the others stay in it. */
    @Test
    fun testUnfinishedRoundGoesOnWithoutADeletedPhrase() {
        val (first, second, third) = listOf("raz", "dwa", "trzy").map {
            FakeLearningEntry(text = it, sourceLanguageCode = "pl")
        }
        val entries = listOf(first, second, third)
        val start = LearningRoundState.start(LearningRoundSelection.FIVE, entries.map { it.id }, sourceLanguage = "pl")
            .copy(initialLevels = entries.associate { it.id to 1 })
        val round = checkNotNull(start.recordAnswer(first.id, start.currentPresentationID, right = false))
        val preferences = InMemoryPreferenceStore()
        LearningRoundCheckpoint.save(round, preferences = preferences)

        val withoutPending = checkNotNull(LearningRoundCheckpoint.peek("pl", listOf(first, second), preferences))
        assertEquals(listOf(second.id, first.id), withoutPending.pendingIDs)
        assertEquals(round.currentPresentationID, withoutPending.currentPresentationID)
        assertEquals(setOf(first.id, second.id), withoutPending.initialLevels?.keys)
        assertTrue(withoutPending.hasValidPartition)

        val withoutCurrent = checkNotNull(LearningRoundCheckpoint.load("pl", listOf(first, third), preferences))
        assertEquals(third.id, withoutCurrent.currentID)
        assertNotEquals(round.currentPresentationID, withoutCurrent.currentPresentationID)

        val withoutAnswered = checkNotNull(LearningRoundCheckpoint.load("pl", listOf(second, third), preferences))
        assertEquals(listOf(second.id, third.id), withoutAnswered.selectedIDs)
        assertEquals(0, withoutAnswered.wrongAttemptCount)
        assertNull(preferences.string(LearningRoundCheckpoint.RECOVERY_KEY))
        // "Undo" of the deletion: the stored round was not rewritten.
        assertEquals(round, LearningRoundCheckpoint.peek("pl", entries, preferences))

        val answered = checkNotNull(round.recordAnswer(second.id, round.currentPresentationID, right = true))
        LearningRoundCheckpoint.save(answered, preferences = preferences)
        assertNull(LearningRoundCheckpoint.peek("pl", listOf(second), preferences), "No phrase is left to ask")
    }

    @Test
    fun testBoundRoundRejectsEntryWhoseLanguageChangedWithoutSaving() {
        val entry = FakeLearningEntry(text = "same", sourceLanguageCode = "pl", translationText = "перевод")
        val round = LearningRoundState.start(LearningRoundSelection.FIVE, listOf(entry.id), sourceLanguage = "en")
        var saved = false
        val applied = LearningAnswerTransaction.apply(
            entry,
            round,
            entry.id,
            round.currentPresentationID,
            right = true,
        ) { saved = true }
        assertNull(applied)
        assertFalse(saved)
        assertEquals(1, entry.learningLevel)
    }

    private fun encode(round: LearningRoundState): ByteArray =
        SwiftJson.encodeToBytes(LearningRoundState.serializer(), round, SwiftJson.Format.compact)
}
