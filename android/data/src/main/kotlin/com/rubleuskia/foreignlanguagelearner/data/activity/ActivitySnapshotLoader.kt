package com.rubleuskia.foreignlanguagelearner.data.activity

import com.rubleuskia.foreignlanguagelearner.core.activity.ActivitySnapshot
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityWordsBuilder
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.db.ReadVocabularyWordEntity
import com.rubleuskia.foreignlanguagelearner.data.db.toRecord
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingKnowledge
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * `ActivitySnapshot.load(container:)`: the reading words with their earliest dates, every activity event and the
 * languages of books, phrases, words and events. Runs on the caller's dispatcher; the statistics cache calls it
 * off the main thread and keeps the result until the next refresh.
 */
object ActivitySnapshotLoader {
    suspend fun load(database: ProfileDatabase): ActivitySnapshot {
        val builder = ActivityWordsBuilder()
        val vocabulary = database.readingVocabulary()
        for (word in vocabulary.words()) builder.remember(word.languageCode, word.normalizedForm, word.firstLearnedAt)
        for (batch in vocabulary.batches()) {
            coroutineContext.ensureActive()
            if (batch.tokenizerVersion != ReadVocabularyWordEntity.TOKENIZER_VERSION) {
                throw ReadingVocabularyException(ReadingVocabularyError.CHANGED)
            }
            for (form in ReadingKnowledge.decode(
                batch.formsData,
            )) builder.remember(batch.languageCode, form, batch.firstLearnedAt)
        }
        val words = builder.build()
        val events = database.userActivityEvents().all().map { it.toRecord() }
        val languages = HashSet<String>()
        database.learningItems().sourceLanguageCodes().mapTo(languages, SourceLanguage::canonical)
        database.dictionaryEntries().all().mapTo(languages) { SourceLanguage.canonical(it.sourceLanguageCode) }
        words.mapTo(languages) { it.language }
        events.mapTo(languages) { it.language }
        return ActivitySnapshot(
            words = words,
            events = events,
            languageCodes = languages.filter { it.isNotEmpty() }.sorted(),
        )
    }
}
