package com.rubleuskia.foreignlanguagelearner.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** A cached sentence translation keyed by the SHA-256 of `[source, target, lowercased text]`. */
@Entity(tableName = "sentence_translations")
data class SentenceTranslationEntity(
    @PrimaryKey val key: String,
    val sourceText: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val translation: String,
    val createdAt: Instant = Instant.now(),
) {
    companion object {
        fun key(text: String, sourceLanguage: String, targetLanguage: String): String {
            val parts =
                listOf(
                    SourceLanguage.canonical(sourceLanguage),
                    SourceLanguage.canonical(targetLanguage),
                    text.lowercase(Locale.ROOT),
                )
            return sha256Hex(Json.encodeToString(ListSerializer(String.serializer()), parts))
        }
    }
}

/** Where a cached sentence translation sits in a book document; the key hashes the location and the translation key. */
@Entity(tableName = "book_sentence_translations", indices = [Index("itemID")])
data class BookSentenceTranslationEntity(
    @PrimaryKey val key: String,
    val itemID: UUID,
    val scope: String,
    val documentDigest: String,
    val location: Int,
    val length: Int,
    val translationKey: String,
) {
    companion object {
        @Suppress("LongParameterList")
        fun key(
            itemID: UUID,
            scope: String,
            documentDigest: String,
            location: Int,
            length: Int,
            translationKey: String,
        ): String =
            sha256Hex("${itemID.toString().uppercase()}|$scope|$documentDigest|$location|$length|$translationKey")
    }
}

fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
