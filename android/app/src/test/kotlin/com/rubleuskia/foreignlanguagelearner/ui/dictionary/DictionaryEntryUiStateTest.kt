package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryEntryRecord
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.data.db.toEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** `DictionaryEntryPage.shareText`: the phrase and its translation joined by an em dash, the phrase alone otherwise. */
class DictionaryEntryUiStateTest {
    private val entry = DictionaryEntryRecord.new(
        text = "dzień dobry",
        sourceItemID = UUID.randomUUID(),
        sourceTitle = "Book",
        sourceLanguageCode = "pl",
    ).toEntity()

    @Test fun shareTextJoinsThePhraseAndItsTranslation() {
        assertEquals(
            "dzień dobry — добрый день",
            DictionaryEntryUiState(entry = entry.copy(translationText = "добрый день")).shareText,
        )
        assertEquals("dzień dobry", DictionaryEntryUiState(entry = entry).shareText)
        assertEquals("dzień dobry", DictionaryEntryUiState(entry = entry.copy(translationText = "")).shareText)
        assertEquals("", DictionaryEntryUiState().shareText)
    }

    /** PAR-16: an unsupported pair offers the help and "Enter my own", not a retry that cannot succeed. */
    @Test
    fun translateNowIsNotOfferedForAnUnsupportedPair() {
        val state = DictionaryEntryUiState(entry = entry)
        fun offered(status: TranslationStatus): Boolean {
            val stored = entry.copy(translationStatusRaw = status.rawValue)
            return offersTranslateNow(stored, state)
        }
        assertFalse(offered(TranslationStatus.UNSUPPORTED))
        assertFalse(offered(TranslationStatus.TRANSLATING))
        assertTrue(offered(TranslationStatus.FAILED))
    }
}
