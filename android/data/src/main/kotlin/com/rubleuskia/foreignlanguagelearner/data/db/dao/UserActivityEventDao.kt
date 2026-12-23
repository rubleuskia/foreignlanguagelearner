package com.rubleuskia.foreignlanguagelearner.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.rubleuskia.foreignlanguagelearner.data.db.UserActivityEventEntity
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.util.UUID

/**
 * The activity rows. The blocking methods serve the synchronous `core` learning transactions and the time
 * recorder, which run on their own background thread; the suspend ones serve coroutines.
 */
@Dao
interface UserActivityEventDao {
    @Query("SELECT * FROM user_activity_events ORDER BY date")
    fun observeAll(): Flow<List<UserActivityEventEntity>>

    @Query("SELECT * FROM user_activity_events ORDER BY date")
    suspend fun all(): List<UserActivityEventEntity>

    /** The rows dated in `[start, end)`. */
    @Query("SELECT * FROM user_activity_events WHERE date >= :start AND date < :end ORDER BY date")
    suspend fun between(start: Instant, end: Instant): List<UserActivityEventEntity>

    @Query("SELECT * FROM user_activity_events WHERE id = :id")
    suspend fun get(id: UUID): UserActivityEventEntity?

    @Upsert
    suspend fun upsert(events: List<UserActivityEventEntity>)

    @Upsert
    fun upsertNow(event: UserActivityEventEntity)

    @Query("DELETE FROM user_activity_events WHERE id = :id")
    fun deleteNow(id: UUID)

    /** The not-reverted event of the entry at exactly this date, if any (`ActivityHistory.event` on iOS). */
    @Query(
        """SELECT * FROM user_activity_events
           WHERE entryID = :entryID AND date = :date AND reverted = 0 LIMIT 1""",
    )
    fun findNow(entryID: UUID, date: Instant): UserActivityEventEntity?

    @Query("UPDATE user_activity_events SET reverted = :reverted WHERE id = :id")
    fun setRevertedNow(id: UUID, reverted: Boolean)

    @Query("UPDATE user_activity_events SET seconds = :seconds WHERE id = :id")
    fun setSecondsNow(id: UUID, seconds: Double)
}
