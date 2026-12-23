package com.rubleuskia.foreignlanguagelearner.data.activity

import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityEventStore
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityHistory
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityInterval
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningEntry
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.dao.UserActivityEventDao
import com.rubleuskia.foreignlanguagelearner.data.db.toEntity
import com.rubleuskia.foreignlanguagelearner.data.db.toRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

/**
 * The activity history of one profile over the `user_activity_events` table: the port of `ActivityHistory` and
 * `UserActivityEvent` in `App/Models/UserActivity.swift`. Level changes and time rows are independent of books and
 * dictionary rows, so deleting a book or a phrase keeps its history. Every write reports to [onWrite], which the
 * statistics cache uses to drop its snapshot.
 */
class ActivityHistoryRepository(private val database: ProfileDatabase, private val onWrite: () -> Unit = {}) {
    private val dao: UserActivityEventDao get() = database.userActivityEvents()

    /**
     * The synchronous store the `core` learning transactions (`LearningAnswerTransaction`, `LearningAnswerUndo`,
     * `LearningPreviewTransaction`) and the time recorder write through. Each call commits on its own, like a
     * SwiftData insert followed by `save`, so it must run off the main thread.
     */
    val store: ActivityEventStore = RoomActivityEventStore()

    /** Records a level change of the entry (`ActivityHistory.levelChange`); `null` when the level did not change. */
    suspend fun levelChange(
        entry: LearningEntry,
        from: Int,
        origin: String,
        now: Instant = Instant.now(),
    ): ActivityRecord? =
        withContext(Dispatchers.IO) { ActivityHistory.levelChange(entry, from, origin, store, now) }

    /** Stores a record that passed the iOS validation (`ActivityRecord.isValid`); a backup restore inserts this way. */
    suspend fun insert(record: ActivityRecord) = withContext(Dispatchers.IO) { store.insert(record) }

    /** The not-reverted event of the entry at exactly this date (`ActivityHistory.event`), if any. */
    suspend fun event(entryID: UUID, date: Instant?): ActivityRecord? {
        if (date == null) return null
        return withContext(Dispatchers.IO) { store.find(entryID, date) }
    }

    /** Undo marks the event reverted instead of deleting it; a backup keeps the local mark. */
    suspend fun setReverted(
        id: UUID,
        reverted: Boolean,
    ) = withContext(Dispatchers.IO) { store.setReverted(id, reverted) }

    suspend fun get(id: UUID): ActivityRecord? = dao.get(id)?.toRecord()

    suspend fun all(): List<ActivityRecord> = dao.all().map { it.toRecord() }

    /** The events dated in the half-open interval, optionally of one language (canonical code). */
    suspend fun events(interval: ActivityInterval, language: String? = null): List<ActivityRecord> {
        val code = language?.let(SourceLanguage::canonical)
        return dao.between(interval.start, interval.end).map { it.toRecord() }
            .filter { code == null || SourceLanguage.canonical(it.language) == code }
    }

    fun observe(): Flow<List<ActivityRecord>> = dao.observeAll().map { rows -> rows.map { it.toRecord() } }

    private inner class RoomActivityEventStore : ActivityEventStore {
        override fun insert(record: ActivityRecord) {
            require(record.isValid) { "Invalid activity record ${record.id}" }
            dao.upsertNow(record.toEntity())
            onWrite()
        }

        override fun delete(id: UUID) {
            dao.deleteNow(id)
            onWrite()
        }

        override fun find(entryID: UUID, date: Instant): ActivityRecord? = dao.findNow(entryID, date)?.toRecord()

        override fun setReverted(id: UUID, reverted: Boolean) {
            dao.setRevertedNow(id, reverted)
            onWrite()
        }

        override fun setSeconds(id: UUID, seconds: Double) {
            dao.setSecondsNow(id, seconds)
            onWrite()
        }
    }
}
