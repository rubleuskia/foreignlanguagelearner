package com.rubleuskia.foreignlanguagelearner.data.vocabulary

import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyBatchEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyWordEntity
import com.rubleuskia.foreignlanguagelearner.data.db.dao.ReadingVocabularyDao
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant

/** The known-word rows of the profile store: per-word rows from the first release and bounded batches since. */
object ReadingKnowledge {
    const val BATCH_SIZE = 2048
    private val json = Json
    private val forms = ListSerializer(String.serializer())

    suspend fun forms(dao: ReadingVocabularyDao): Map<String, Set<String>> {
        val result = HashMap<String, MutableSet<String>>()
        for (word in dao.words()) result.getOrPut(SourceLanguage.canonical(word.languageCode)) {
            HashSet()
        } += word.normalizedForm
        for (batch in dao.batches()) {
            if (batch.tokenizerVersion != ReadVocabularyWordEntity.TOKENIZER_VERSION) {
                throw ReadingVocabularyException(
                    ReadingVocabularyError.CHANGED,
                )
            }
            result.getOrPut(SourceLanguage.canonical(batch.languageCode)) { HashSet() } += decode(batch.formsData)
        }
        return result
    }

    /** Every known word with its earliest date, for exports and restore previews. */
    suspend fun words(dao: ReadingVocabularyDao): List<ReadVocabularyWordEntity> {
        val result = dao.words().associateByTo(HashMap()) { it.key }
        for (batch in dao.batches()) {
            if (batch.tokenizerVersion != ReadVocabularyWordEntity.TOKENIZER_VERSION) {
                throw ReadingVocabularyException(
                    ReadingVocabularyError.CHANGED,
                )
            }
            for (form in decode(batch.formsData)) {
                val key = ReadVocabularyWordEntity.key(batch.languageCode, form)
                val existing = result[key]
                if (existing != null && existing.firstLearnedAt <= batch.firstLearnedAt) continue
                result[key] = ReadVocabularyWordEntity(batch.languageCode, form, batch.firstLearnedAt)
            }
        }
        return result.values.toList()
    }

    fun encode(forms: Set<String>): List<String> =
        forms.sorted().chunked(BATCH_SIZE).map { json.encodeToString(this.forms, it) }

    fun decode(data: String): List<String> = json.decodeFromString(forms, data)

    suspend fun insert(dao: ReadingVocabularyDao, blobs: List<String>, language: String, date: Instant = Instant.now()) {
        if (blobs.isEmpty()) return
        dao.insertBatches(
            blobs.map { ReadVocabularyBatchEntity(languageCode = language, formsData = it, firstLearnedAt = date) },
        )
    }
}
