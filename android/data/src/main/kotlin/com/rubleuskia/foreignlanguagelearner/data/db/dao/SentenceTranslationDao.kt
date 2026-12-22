package com.rubleuskia.foreignlanguagelearner.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.rubleuskia.foreignlanguagelearner.data.db.BookSentenceTranslationEntity
import com.rubleuskia.foreignlanguagelearner.data.db.SentenceTranslationEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

@Dao
interface SentenceTranslationDao {
    @Query("SELECT * FROM sentence_translations WHERE `key` = :key")
    suspend fun get(key: String): SentenceTranslationEntity?

    @Upsert
    suspend fun upsert(translation: SentenceTranslationEntity)

    @Query(
        "SELECT * FROM book_sentence_translations WHERE itemID = :itemID AND scope = :scope AND documentDigest = :digest",
    )
    fun observeBookSentences(itemID: UUID, scope: String, digest: String): Flow<List<BookSentenceTranslationEntity>>

    @Upsert
    suspend fun upsertBookSentence(sentence: BookSentenceTranslationEntity)

    @Query("DELETE FROM book_sentence_translations WHERE itemID = :itemID")
    suspend fun deleteBookSentences(itemID: UUID)
}
