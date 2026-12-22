package com.rubleuskia.foreignlanguagelearner.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.rubleuskia.foreignlanguagelearner.data.db.UserActivityEventEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface UserActivityEventDao {
    @Query("SELECT * FROM user_activity_events ORDER BY date")
    fun observeAll(): Flow<List<UserActivityEventEntity>>

    @Query("SELECT * FROM user_activity_events ORDER BY date")
    suspend fun all(): List<UserActivityEventEntity>

    @Upsert
    suspend fun upsert(events: List<UserActivityEventEntity>)
}
