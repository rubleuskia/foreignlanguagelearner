package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftDate
import java.time.Instant
import java.util.UUID

/** A mutable in-memory dictionary entry, the shape `DictionaryEntry(text:item:segmentIndex:)` gives on iOS. */
class FakeLearningEntry(
    override val id: UUID = UUID.randomUUID(),
    override var text: String = "zamek",
    override var sourceLanguageCode: String = "pl",
    override var targetLanguageCode: String = "ru",
    override var translationText: String? = "замок",
    override var translationStatus: TranslationStatus = TranslationStatus.READY,
    override var createdAt: Instant = Instant.now(),
    override var learningLevel: Int = 1,
    override var levelChangedAt: Instant? = SwiftDate.DISTANT_PAST,
) : LearningEntry

fun trainingEntry(level: Int, text: String = "zamek"): FakeLearningEntry = FakeLearningEntry(
    text = text,
    learningLevel = level,
)
