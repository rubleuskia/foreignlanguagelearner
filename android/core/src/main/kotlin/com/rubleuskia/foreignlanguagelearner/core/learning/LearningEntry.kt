package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import java.time.Instant
import java.util.UUID

/**
 * The part of a dictionary entry the learning logic reads and writes. The data layer's entity
 * implements it; the learning transactions mutate `learningLevel` and `levelChangedAt` in place
 * and roll them back when the caller's save fails, exactly like the iOS SwiftData model.
 */
interface LearningEntry {
    val id: UUID
    val text: String
    val sourceLanguageCode: String
    val targetLanguageCode: String
    val translationText: String?
    val translationStatus: TranslationStatus
    val createdAt: Instant
    var learningLevel: Int
    var levelChangedAt: Instant?
}

val LearningEntry.hasTranslation: Boolean
    get() = translationText?.let { SwiftText.trimWhitespaceAndNewlines(it).isNotEmpty() } == true

val LearningEntry.isReviewEligible: Boolean
    get() = targetLanguageCode == "ru" && hasTranslation && translationStatus == TranslationStatus.READY

val LearningEntry.isLearningEligible: Boolean
    get() = isReviewEligible && learningLevel < LearningLevel.LEARNT

object LearningEntries {
    /** `SourceLanguage.entries(_:language:)`: the entries whose canonical source language matches. */
    fun <T : LearningEntry> inLanguage(entries: List<T>, language: String): List<T> {
        val code = SourceLanguage.canonical(language)
        return entries.filter { SourceLanguage.canonical(it.sourceLanguageCode) == code }
    }
}

object LearningLevel {
    const val NEW = 1
    const val LEARNT = 4

    fun adjusted(level: Int, correct: Boolean): Int =
        if (correct) minOf(LEARNT, maxOf(NEW, level) + 1) else maxOf(NEW, minOf(LEARNT, level) - 1)

    /** Level titles as English keys; the UI localizes them. */
    fun title(level: Int): String = when (level) {
        1 -> "New"
        2 -> "Learning"
        3 -> "Practising"
        else -> "Learnt"
    }
}
