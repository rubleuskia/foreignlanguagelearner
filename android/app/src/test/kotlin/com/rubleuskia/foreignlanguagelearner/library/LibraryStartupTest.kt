package com.rubleuskia.foreignlanguagelearner.library

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.util.UUID

/** `LearningCooldown.backfill` at app start (`ContentView.task` on iOS): dateless entries get a level date once. */
@RunWith(RobolectricTestRunner::class)
class LibraryStartupTest {
    private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val item = LearningItemEntity(
        id = UUID.randomUUID(),
        title = "Antek",
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "t.txt",
        duration = 0.0,
    )

    @After fun close() = database.close()

    private fun entry(text: String, levelChangedAt: Instant?) = DictionaryEntryEntity(
        id = UUID.randomUUID(),
        text = text,
        sourceItemID = item.id,
        sourceTitle = item.title,
        segmentIndex = 0,
        learningLevel = 2,
        levelChangedAt = levelChangedAt,
    )

    @Test fun datelessEntriesGetTheStartDateAndDatedOnesKeepTheirs() = runBlocking {
        val dated = Instant.ofEpochSecond(1_700_000_000)
        val now = Instant.ofEpochSecond(1_700_100_000)
        val missing = entry("kot", null)
        val kept = entry("pies", dated)
        database.learningItems().upsert(item)
        database.dictionaryEntries().upsert(listOf(missing, kept))

        LibraryStartup.backfillLevelDates(database.dictionaryEntries(), now)

        assertEquals(now, database.dictionaryEntries().get(missing.id)?.levelChangedAt)
        assertEquals(dated, database.dictionaryEntries().get(kept.id)?.levelChangedAt)
        assertEquals(2, database.dictionaryEntries().get(missing.id)?.learningLevel)
    }
}
