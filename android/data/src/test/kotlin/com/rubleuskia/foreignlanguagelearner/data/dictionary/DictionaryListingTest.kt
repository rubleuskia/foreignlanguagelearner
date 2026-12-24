package com.rubleuskia.foreignlanguagelearner.data.dictionary

import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationOrigin
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.data.translation.TestEntries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DictionaryListingTest {
    private val book = TestEntries.item("Alpha")
    private val other = TestEntries.item("Beta")
    private val english = TestEntries.item("Gamma", language = "en")
    private val translated = TestEntries.entry("kot", book).copy(
        translationText = "кошка",
        translationOriginRaw = TranslationOrigin.APPLE.rawValue,
        translationStatusRaw = TranslationStatus.READY.rawValue,
        userNote = "furry",
    )
    private val pending = TestEntries.entry("pies", other)
    private val learnt = TestEntries.entry("dom", book).copy(
        translationText = "дом",
        translationStatusRaw = TranslationStatus.READY.rawValue,
        learningLevel = 4,
        levelChangedAt = Instant.now(),
    )
    private val foreign = TestEntries.entry("cat", english)
    private val all = listOf(translated, pending, learnt, foreign)

    @Test fun languageFilterSearchAndGroupingFollowTheList() {
        val polish = DictionaryListing.inLanguage(all, "pl-PL")
        assertEquals(listOf("kot", "pies", "dom"), polish.map { it.text })
        assertEquals(listOf("kot"), DictionaryListing.visible(polish, DictionaryFilter.ALL, "FURRY").map { it.text })
        // R3-AND1-01: the phrase, the translation and the note, with no Polish keyboard and with a space at the end.
        val word = TestEntries.entry("łąka", book).copy(translationText = "луг", userNote = "Żółta")
        for (query in listOf("laka ", "ЛУГ", "zolta")) {
            assertEquals(query, listOf(word), DictionaryListing.visible(polish + word, DictionaryFilter.ALL, query))
        }
        assertEquals(
            listOf("kot", "pies"),
            DictionaryListing.visible(polish, DictionaryFilter.LEARNING, "").map { it.text },
        )
        assertEquals(listOf("dom"), DictionaryListing.visible(polish, DictionaryFilter.LEARNT, "").map { it.text })
        assertEquals(listOf("kot"), DictionaryListing.visible(polish, DictionaryFilter.READY, "").map { it.text })
        assertEquals(
            listOf("Alpha" to 2, "Beta" to 1),
            DictionaryListing.groups(polish).map { it.title to it.entries.size },
        )
        assertEquals(mapOf(1 to 2, 2 to 0, 3 to 0, 4 to 1), DictionaryListing.levelCounts(polish))
        assertEquals(mapOf("pl" to 3, "en" to 1), DictionaryListing.countsByLanguage(all))
    }

    @Test fun dueLabelsAndNextReadyFollowCooldowns() {
        assertEquals(DueLabel.New, DictionaryListing.dueLabel(pending))
        assertEquals(DueLabel.ToRepeat, DictionaryListing.dueLabel(translated))
        assertEquals(DueLabel.Learnt, DictionaryListing.dueLabel(learnt))
        assertTrue(DictionaryListing.showsTranslation(translated))
        assertFalse(DictionaryListing.showsTranslation(pending))
        assertEquals(NextReady.WaitingForTranslation, DictionaryListing.nextReady(listOf(pending)))
        assertEquals(NextReady.AddPhrases, DictionaryListing.nextReady(emptyList()))
        assertTrue(DictionaryListing.nextReady(listOf(learnt)) is NextReady.In)
        assertEquals(ShortDuration(ShortDuration.Unit.DAYS, 2), ShortDuration.of(36.0 * 3600))
        assertEquals(ShortDuration(ShortDuration.Unit.HOURS, 2), ShortDuration.of(3601.0))
        assertEquals(ShortDuration(ShortDuration.Unit.MINUTES, 1), ShortDuration.of(10.0))
    }
}
