package com.rubleuskia.foreignlanguagelearner.data.dictionary

import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity

/**
 * Where a learning-level change is recorded (`ActivityHistory.levelChange` on iOS). The activity phase binds the
 * real sink over `UserActivityEventDao`; until then [NoOpLevelChangeSink] is bound.
 */
fun interface LevelChangeSink {
    /** [entry] already carries the new level and `levelChangedAt`; [from] is the previous level. */
    suspend fun levelChanged(entry: DictionaryEntryEntity, from: Int, origin: String)
}

object NoOpLevelChangeSink : LevelChangeSink {
    override suspend fun levelChanged(entry: DictionaryEntryEntity, from: Int, origin: String) = Unit
}
