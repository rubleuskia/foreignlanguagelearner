package com.rubleuskia.foreignlanguagelearner.core.activity

import com.rubleuskia.foreignlanguagelearner.core.learning.LearningEntry
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import java.time.Instant

object ActivityHistory {
    /** Records a level change of the entry; `null` when nothing changed or no store is attached. */
    fun levelChange(
        entry: LearningEntry,
        from: Int,
        origin: String,
        store: ActivityEventStore?,
        now: Instant = Instant.now(),
    ): ActivityRecord? {
        if (store == null || from == entry.learningLevel) return null
        val record = ActivityRecord(
            language = SourceLanguage.canonical(entry.sourceLanguageCode),
            date = entry.levelChangedAt ?: now,
            kind = ActivityRecord.KIND_LEVEL,
            entryID = entry.id,
            phrase = entry.text,
            translation = entry.translationText ?: "",
            fromLevel = from,
            toLevel = entry.learningLevel,
            origin = origin,
        )
        store.insert(record)
        return record
    }

    fun event(entry: LearningEntry, date: Instant?, store: ActivityEventStore?): ActivityRecord? {
        if (store == null || date == null) return null
        return store.find(entry.id, date)
    }
}
