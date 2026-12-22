package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.UUID

/** One known word form; the key is the JSON array `[language, form]`, as `ReadVocabularyWord.key` on iOS. */
@Entity(tableName = "read_vocabulary_words")
data class ReadVocabularyWordEntity(
    @PrimaryKey val key: String,
    val languageCode: String,
    val normalizedForm: String,
    val firstLearnedAt: Instant,
    @ColumnInfo(defaultValue = "1") val tokenizerVersion: Int = TOKENIZER_VERSION,
) {
    constructor(languageCode: String, normalizedForm: String, firstLearnedAt: Instant) :
        this(key(languageCode, normalizedForm), languageCode, normalizedForm, firstLearnedAt)

    companion object {
        const val TOKENIZER_VERSION = 1

        fun key(languageCode: String, normalizedForm: String): String =
            Json.encodeToString(ListSerializer(String.serializer()), listOf(languageCode, normalizedForm))
    }
}

/** Append-only knowledge learned in one operation: a JSON array of at most 2048 forms per row. */
@Entity(tableName = "read_vocabulary_batches")
data class ReadVocabularyBatchEntity(
    @PrimaryKey val id: UUID = UUID.randomUUID(),
    val languageCode: String,
    val formsData: String,
    val firstLearnedAt: Instant = Instant.now(),
    @ColumnInfo(defaultValue = "1") val tokenizerVersion: Int = ReadVocabularyWordEntity.TOKENIZER_VERSION,
)
