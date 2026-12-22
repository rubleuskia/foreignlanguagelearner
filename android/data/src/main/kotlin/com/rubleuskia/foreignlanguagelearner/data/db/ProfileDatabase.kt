package com.rubleuskia.foreignlanguagelearner.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import java.io.File

/**
 * The profile's learning data, one `default.db` per profile (the counterpart of the iOS `default.store`).
 * The seven entities of the iOS model arrive in later phases; the schema stays additive, as on iOS.
 */
@Database(entities = [ProfileMetadataEntity::class], version = 1, exportSchema = true)
abstract class ProfileDatabase : RoomDatabase() {
    abstract fun metadata(): ProfileMetadataDao

    companion object {
        fun open(context: Context, file: File): ProfileDatabase {
            file.parentFile?.mkdirs()
            return Room.databaseBuilder(context, ProfileDatabase::class.java, file.absolutePath).build()
        }
    }
}
