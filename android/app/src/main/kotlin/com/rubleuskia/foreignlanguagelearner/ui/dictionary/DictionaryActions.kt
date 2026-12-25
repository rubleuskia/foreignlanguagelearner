package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryFilter

/** What the Dictionary tab can ask for; the tests record it. */
class DictionaryActions(
    val setLanguage: (String) -> Unit = {},
    val setFilter: (DictionaryFilter) -> Unit = {},
    val setSearch: (String) -> Unit = {},
    val resumeRound: () -> Unit = {},
    val startRound: () -> Unit = {},
    val open: (DictionaryEntryEntity) -> Unit = {},
    val delete: (DictionaryEntryEntity) -> Unit = {},
    val undoDelete: () -> Unit = {},
)
