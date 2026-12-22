package com.rubleuskia.foreignlanguagelearner.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Dao
interface DictionaryEntryDao {
    @Query("SELECT * FROM dictionary_entries ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DictionaryEntryEntity>>

    @Query("SELECT * FROM dictionary_entries")
    suspend fun all(): List<DictionaryEntryEntity>

    @Query("SELECT * FROM dictionary_entries WHERE id = :id")
    fun observe(id: UUID): Flow<DictionaryEntryEntity?>

    @Query("SELECT * FROM dictionary_entries WHERE id = :id")
    suspend fun get(id: UUID): DictionaryEntryEntity?

    @Query("SELECT * FROM dictionary_entries WHERE localSourceItemID = :itemID")
    suspend fun byLocalSourceItem(itemID: UUID): List<DictionaryEntryEntity>

    @Query(
        """SELECT localSourceItemID AS itemID, COUNT(*) AS count FROM dictionary_entries
           WHERE localSourceItemID IS NOT NULL GROUP BY localSourceItemID""",
    )
    fun observeCountsByItem(): Flow<List<ItemPhraseCount>>

    @Query("SELECT COUNT(*) FROM dictionary_entries WHERE localSourceItemID = :itemID")
    suspend fun countByLocalSourceItem(itemID: UUID): Int

    @Upsert
    suspend fun upsert(entries: List<DictionaryEntryEntity>)

    @Upsert
    suspend fun upsert(entry: DictionaryEntryEntity)

    @Query("DELETE FROM dictionary_entries WHERE id = :id")
    suspend fun deleteById(id: UUID)

    @Query("DELETE FROM dictionary_entries WHERE localSourceItemID = :itemID")
    suspend fun deleteByLocalSourceItem(itemID: UUID)
}

data class ItemPhraseCount(val itemID: UUID, val count: Int)
