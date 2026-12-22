package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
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
