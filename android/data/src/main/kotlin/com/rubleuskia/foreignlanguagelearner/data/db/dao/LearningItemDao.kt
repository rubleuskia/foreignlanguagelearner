package com.rubleuskia.foreignlanguagelearner.data.db.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Upsert
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Dao
interface LearningItemDao {
    @Query("SELECT * FROM learning_items ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<LearningItemEntity>>

    @Query("SELECT * FROM learning_items ORDER BY createdAt DESC")
    suspend fun all(): List<LearningItemEntity>

    @Query("SELECT * FROM learning_items WHERE id = :id")
    fun observe(id: UUID): Flow<LearningItemEntity?>

    /** The language of every book without loading its segments (`propertiesToFetch` on iOS). */
    @Query("SELECT sourceLanguageCode FROM learning_items")
    suspend fun sourceLanguageCodes(): List<String>

    @Query("SELECT * FROM learning_items WHERE id = :id")
    suspend fun get(id: UUID): LearningItemEntity?

    @Query("SELECT COUNT(*) FROM learning_items WHERE id = :id")
    suspend fun count(id: UUID): Int

    @Query("SELECT * FROM learning_items WHERE builtinLibraryID = :bookID LIMIT 1")
    suspend fun byBuiltinLibraryID(bookID: String): LearningItemEntity?

    @Upsert
    suspend fun upsert(item: LearningItemEntity)

    @Delete
    suspend fun delete(item: LearningItemEntity)

    @Query("DELETE FROM learning_items WHERE id = :id")
    suspend fun deleteById(id: UUID)

    @Query("UPDATE learning_items SET lastPlayedAt = :at WHERE id = :id")
    suspend fun markPlayed(id: UUID, at: Long)

    @Query("UPDATE learning_items SET builtinLibraryID = :bookID WHERE id = :id")
    suspend fun setBuiltinLibraryID(id: UUID, bookID: String?)
}
