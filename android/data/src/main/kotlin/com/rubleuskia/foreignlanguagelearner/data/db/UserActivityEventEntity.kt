package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import java.time.Instant
import java.util.UUID

/** A reading-time or level-change record; the same fields as `UserActivityEvent` in `App/Models/UserActivity.swift`. */
@Entity(tableName = "user_activity_events")
data class UserActivityEventEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val language: String,
    val date: Instant,
    val kind: String,
    @ColumnInfo(defaultValue = "0") val seconds: Double = 0.0,
    val entryID: UUID? = null,
    @ColumnInfo(defaultValue = "") val phrase: String = "",
    @ColumnInfo(defaultValue = "") val translation: String = "",
    @ColumnInfo(defaultValue = "0") val fromLevel: Int = 0,
    @ColumnInfo(defaultValue = "0") val toLevel: Int = 0,
    @ColumnInfo(defaultValue = "") val origin: String = "",
    @ColumnInfo(defaultValue = "0") val reverted: Boolean = false,
)

/** The event as the portable activity and backup logic of `core` reads it. */
fun UserActivityEventEntity.toRecord(): ActivityRecord = ActivityRecord(
    id = id,
    language = language,
    date = date,
    kind = kind,
    seconds = seconds,
    entryID = entryID,
    phrase = phrase,
    translation = translation,
    fromLevel = fromLevel,
    toLevel = toLevel,
    origin = origin,
    reverted = reverted,
)

/** The row a `core` activity record is stored as. */
fun ActivityRecord.toEntity(): UserActivityEventEntity = UserActivityEventEntity(
    id = id,
    language = language,
    date = date,
    kind = kind,
    seconds = seconds,
    entryID = entryID,
    phrase = phrase,
    translation = translation,
    fromLevel = fromLevel,
    toLevel = toLevel,
    origin = origin,
    reverted = reverted,
)
