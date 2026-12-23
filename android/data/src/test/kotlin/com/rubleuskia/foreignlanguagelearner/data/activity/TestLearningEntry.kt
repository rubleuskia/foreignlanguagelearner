package com.rubleuskia.foreignlanguagelearner.data.activity

import com.rubleuskia.foreignlanguagelearner.core.dictionary.TranslationStatus
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningEntry
import java.time.Instant
import java.util.UUID

/** The `entry(_:level:)` helper of `UserActivityTests.swift`: "dzień dobry" with a ready translation. */
class TestLearningEntry(
    override val id: UUID = UUID.randomUUID(),
    override val text: String = "dzień dobry",
    override val sourceLanguageCode: String = "pl",
    override val targetLanguageCode: String = "ru",
    override val translationText: String? = "добрый день",
    override val translationStatus: TranslationStatus = TranslationStatus.READY,
    override val createdAt: Instant = Instant.now(),
    override var learningLevel: Int = 2,
    override var levelChangedAt: Instant? = null,
) : LearningEntry
