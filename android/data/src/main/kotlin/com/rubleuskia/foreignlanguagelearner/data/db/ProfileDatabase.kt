package com.rubleuskia.foreignlanguagelearner.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.rubleuskia.foreignlanguagelearner.data.db.dao.DictionaryEntryDao
import com.rubleuskia.foreignlanguagelearner.data.db.dao.LearningItemDao
import com.rubleuskia.foreignlanguagelearner.data.db.dao.ReadingVocabularyDao
import com.rubleuskia.foreignlanguagelearner.data.db.dao.SentenceTranslationDao
import com.rubleuskia.foreignlanguagelearner.data.db.dao.UserActivityEventDao
import java.io.File

/**
 * The profile store `default.db`: the seven record types of the iOS SwiftData store.
 * Version 2 replaces the phase-0 `profile_metadata` placeholder; the app is unpublished, so the move is destructive.
 */
@Database(
    entities = [
        LearningItemEntity::class, DictionaryEntryEntity::class, ReadVocabularyWordEntity::class,
        ReadVocabularyBatchEntity::class, UserActivityEventEntity::class, SentenceTranslationEntity::class,
        BookSentenceTranslationEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class ProfileDatabase : RoomDatabase() {
    abstract fun learningItems(): LearningItemDao
    abstract fun dictionaryEntries(): DictionaryEntryDao
    abstract fun readingVocabulary(): ReadingVocabularyDao
    abstract fun userActivityEvents(): UserActivityEventDao
    abstract fun sentenceTranslations(): SentenceTranslationDao

    /**
     * Closes the database once the queries already running have ended. A cancelled query still runs to its end, and one
     * that reaches a closed database throws past the cancellation and ends the process.
     */
    fun closeAfterQueries() {
        (queryExecutor as? QueryExecutor)?.awaitIdle()
        close()
    }

    companion object {
        fun open(context: Context, file: File): ProfileDatabase {
            file.parentFile?.mkdirs()
            return Room.databaseBuilder(context, ProfileDatabase::class.java, file.absolutePath)
                .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1)
                .setQueryExecutor(QueryExecutor())
                .build()
        }

        fun inMemory(context: Context): ProfileDatabase =
            Room.inMemoryDatabaseBuilder(context, ProfileDatabase::class.java).allowMainThreadQueries().build()
    }
}
