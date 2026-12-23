package com.rubleuskia.foreignlanguagelearner.data.activity

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.data.translation.TestEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A level set through the dictionary store reaches the activity history as a `levelChange` row. */
@RunWith(RobolectricTestRunner::class)
class ActivityLevelChangeSinkTest {
    private lateinit var database: ProfileDatabase
    private lateinit var history: ActivityHistoryRepository
    private lateinit var store: DictionaryStore

    @Before
    fun open() {
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        history = ActivityHistoryRepository(database)
        store = DictionaryStore(database, settings = null, ActivityLevelChangeSink(history), CoroutineScope(SupervisorJob()))
    }

    @After
    fun close() = database.close()

    @Test
    fun settingALevelWritesAnActivityRecord() = runTest {
        val item = TestEntries.item(language = "pl")
        database.learningItems().upsert(item)
        val entry = TestEntries.entry("agitacja", item)
        store.insert(entry.copy(translationText = "агитация"))

        store.setLevel(entry.id, level = 3, origin = "learning")

        val records = history.all()
        assertEquals(1, records.size)
        val record = records.single()
        assertEquals(ActivityRecord.KIND_LEVEL, record.kind)
        assertEquals(entry.id, record.entryID)
        assertEquals(1, record.fromLevel)
        assertEquals(3, record.toLevel)
        assertEquals("learning", record.origin)
        assertEquals("agitacja", record.phrase)
        assertEquals("pl", record.language)
        assertTrue(record.isPromotion)
    }

    @Test
    fun anUnchangedLevelWritesNothing() = runTest {
        val item = TestEntries.item()
        database.learningItems().upsert(item)
        val entry = TestEntries.entry("dom", item)
        store.insert(entry)

        store.setLevel(entry.id, level = entry.learningLevel)

        assertTrue(history.all().isEmpty())
    }
}
