package com.rubleuskia.foreignlanguagelearner.data.activity

import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.LevelChangeSink
import com.rubleuskia.foreignlanguagelearner.data.dictionary.learningEntry

/**
 * The dictionary's [LevelChangeSink] over the profile's [ActivityHistoryRepository]: a level set on the phrase page
 * or by a practice answer becomes a `levelChange` row of the activity history, as `ActivityHistory.levelChange` on
 * iOS. Both live in the profile component, so the row always lands in the profile that owns the entry.
 */
class ActivityLevelChangeSink(private val history: ActivityHistoryRepository) : LevelChangeSink {
    override suspend fun levelChanged(entry: DictionaryEntryEntity, from: Int, origin: String) {
        history.levelChange(entry.learningEntry(), from, origin)
    }
}
