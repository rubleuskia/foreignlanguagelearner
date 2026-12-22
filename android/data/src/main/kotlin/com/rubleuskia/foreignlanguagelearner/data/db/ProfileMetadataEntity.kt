package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * Profile-level markers that on iOS live next to the store (for example the reading-vocabulary migration version).
 * Room needs at least one entity; the seven learning entities of the iOS model arrive in phase 2.
 */
@Entity(tableName = "profile_metadata")
data class ProfileMetadataEntity(
    @PrimaryKey val key: String,
    val value: String,
)

@Dao
interface ProfileMetadataDao {
    @Query("SELECT * FROM profile_metadata WHERE `key` = :key")
    suspend fun get(key: String): ProfileMetadataEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entry: ProfileMetadataEntity)
}
