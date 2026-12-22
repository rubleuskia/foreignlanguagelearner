package com.rubleuskia.foreignlanguagelearner.data.dictionary

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSourceResolver
import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningEntry
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.toRecord
import java.time.Instant
import java.util.UUID

/**
 * A stored entry as the `core` learning logic reads it. The Room entity is immutable, so the mutable level fields
 * start from the entity's values; the store writes them back through `copy`.
 */
class DictionaryLearningEntry(val entity: DictionaryEntryEntity) : LearningEntry {
    override val id: UUID get() = entity.id
    override val text: String get() = entity.text
    override val sourceLanguageCode: String get() = entity.sourceLanguageCode
    override val targetLanguageCode: String get() = entity.targetLanguageCode
    override val translationText: String? get() = entity.translationText
    override val translationStatus: TranslationStatus get() = entity.translationStatus
    override val createdAt: Instant get() = entity.createdAt
    override var learningLevel: Int = entity.learningLevel
    override var levelChangedAt: Instant? = entity.levelChangedAt
}

fun DictionaryEntryEntity.learningEntry(): LearningEntry = DictionaryLearningEntry(this)

/** The fields the phrase audio resolver reads. */
fun DictionaryEntryEntity.audioSnapshot(): PhraseAudioSourceResolver.EntrySnapshot = toRecord().phraseAudioEntry()

/** The book as the phrase audio resolver sees it; playback progress is dropped, as `ItemSnapshot.of` does. */
fun LearningItemEntity.audioSnapshot(): PhraseAudioSourceResolver.ItemSnapshot = PhraseAudioSourceResolver.ItemSnapshot.of(
    id = id,
    title = title,
    mediaFilename = mediaFilename,
    duration = duration,
    segments = segments,
    resourceRevision = resourceRevision,
    tracks = tracks,
)
