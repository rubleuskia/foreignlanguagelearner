package com.rubleuskia.foreignlanguagelearner.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyBatchEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyWordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ReadingVocabularyDao {
    @Query("SELECT * FROM read_vocabulary_words")
    suspend fun words(): List<ReadVocabularyWordEntity>

    @Query("SELECT * FROM read_vocabulary_batches")
    suspend fun batches(): List<ReadVocabularyBatchEntity>

    @Query("SELECT COUNT(*) FROM read_vocabulary_batches")
    fun observeBatchCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM read_vocabulary_words")
    suspend fun wordCount(): Int

    @Query("SELECT COUNT(*) FROM read_vocabulary_batches")
    suspend fun batchCount(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWords(words: List<ReadVocabularyWordEntity>)

    @Upsert
    suspend fun upsertWords(words: List<ReadVocabularyWordEntity>)

    @Insert
    suspend fun insertBatches(batches: List<ReadVocabularyBatchEntity>)
}
