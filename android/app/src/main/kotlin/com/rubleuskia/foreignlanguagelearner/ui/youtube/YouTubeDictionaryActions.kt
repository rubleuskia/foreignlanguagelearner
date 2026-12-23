package com.rubleuskia.foreignlanguagelearner.ui.youtube

import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextSelection

/**
 * What the YouTube reader's selection dock does with a selection (`SelectionTranslationPreview` and the dictionary
 * on iOS). The reader only calls; the dictionary module binds the implementation in `YouTubeModule`. Until then
 * [None] keeps the dock visible with its buttons disabled.
 */
interface YouTubeDictionaryActions {
    /** Whether the dock may offer "Add to Dictionary" and "Explain" for this item. */
    fun isAvailable(item: LearningItemEntity): Boolean

    fun isInDictionary(item: LearningItemEntity, selection: ReaderTextSelection): Boolean

    fun quickTranslation(item: LearningItemEntity, selection: ReaderTextSelection): String?

    fun add(item: LearningItemEntity, selection: ReaderTextSelection)

    fun explain(item: LearningItemEntity, selection: ReaderTextSelection)

    fun sentence(item: LearningItemEntity, selection: ReaderTextSelection)

    object None : YouTubeDictionaryActions {
        override fun isAvailable(item: LearningItemEntity) = false

        override fun isInDictionary(item: LearningItemEntity, selection: ReaderTextSelection) = false

        override fun quickTranslation(item: LearningItemEntity, selection: ReaderTextSelection): String? = null

        override fun add(item: LearningItemEntity, selection: ReaderTextSelection) = Unit

        override fun explain(item: LearningItemEntity, selection: ReaderTextSelection) = Unit

        override fun sentence(item: LearningItemEntity, selection: ReaderTextSelection) = Unit
    }
}
