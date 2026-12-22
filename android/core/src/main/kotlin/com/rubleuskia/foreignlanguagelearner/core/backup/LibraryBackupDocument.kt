package com.rubleuskia.foreignlanguagelearner.core.backup

import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationRecord
import com.rubleuskia.foreignlanguagelearner.core.json.Base64BytesSerializer
import com.rubleuskia.foreignlanguagelearner.core.json.SecondsSince2001Serializer
import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningCooldown
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundState
import com.rubleuskia.foreignlanguagelearner.core.library.LearningPart
import com.rubleuskia.foreignlanguagelearner.core.settings.AppLanguage
import com.rubleuskia.foreignlanguagelearner.core.settings.ContextAnalysisSettings
import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

/**
 * The library backup (`foreign-language-learner.library`, schema 1): the dictionary file embedded as
 * base64, per-book progress keyed by fingerprint, preferences, training checkpoints, activity and
 * the word explanation cache. Dates are `Double` seconds since 2001 like the default `JSONEncoder`.
 */
@Serializable
data class LibraryBackupDocument(
    val format: String,
    val schemaVersion: Int,
    @Serializable(with = SecondsSince2001Serializer::class) val exportedAt: Instant,
    @Serializable(with = Base64BytesSerializer::class) val dictionary: ByteArray,
    val books: List<Book>,
    val settings: Settings,
    val round: LearningRoundState? = null,
    val rounds: Map<String, LearningRoundState>? = null,
    val activity: List<ActivityRecord>? = null,
    val wordExplanations: List<WordExplanationRecord>,
) {
    @Serializable
    data class Book(
        @Serializable(with = UuidSerializer::class) val id: UUID,
        val fingerprint: String,
        val title: String,
        @Serializable(with = SecondsSince2001Serializer::class) val createdAt: Instant,
        val sourceLanguage: String,
        val lastPosition: Double,
        val lastTrackID: String? = null,
        val isCompleted: Boolean,
        val migrationVersion: Int,
        val parts: List<LearningPart>,
        val tracks: List<Track>,
        val readingCharacterOffset: Int? = null,
        val sourceLanguageLockedByHistory: Boolean? = null,
        @Serializable(with = SecondsSince2001Serializer::class) val lastPlayedAt: Instant? = null,
        val bundledCoverName: String? = null,
        val builtinLibraryID: String? = null,
    )

    @Serializable
    data class Track(val id: String, val lastPosition: Double, val isCompleted: Boolean)

    @Serializable
    data class Settings(
        val interfaceLanguage: String? = null,
        val activeSourceLanguage: String? = null,
        val newBookSourceLanguage: String? = null,
        val cloudEnabled: Boolean,
        val cooldowns: List<Double>,
    ) {
        fun apply(preferences: PreferenceStore) {
            if (interfaceLanguage != null && interfaceLanguage in AppLanguage.supported) {
                preferences.set(AppLanguage.KEY, interfaceLanguage)
            }
            if (activeSourceLanguage != null) {
                preferences.set(
                    SourceLanguage.ACTIVE_KEY,
                    SourceLanguage.canonical(activeSourceLanguage),
                )
            }
            if (newBookSourceLanguage != null && SourceLanguage.isSupported(newBookSourceLanguage)) {
                preferences.set(SourceLanguage.IMPORT_KEY, SourceLanguage.canonical(newBookSourceLanguage))
            }
            ContextAnalysisSettings.setCloudAnalysisEnabled(cloudEnabled, preferences)
            cooldowns.forEachIndexed { index, hours -> preferences.set(LearningCooldown.settingKey(index + 1), hours) }
        }

        companion object {
            const val COOLDOWN_LEVELS = 3

            fun from(preferences: PreferenceStore): Settings = Settings(
                interfaceLanguage = AppLanguage.resolved(preferences.string(AppLanguage.KEY)),
                activeSourceLanguage = preferences.string(SourceLanguage.ACTIVE_KEY),
                newBookSourceLanguage = preferences.string(SourceLanguage.IMPORT_KEY),
                cloudEnabled = ContextAnalysisSettings.isCloudAnalysisEnabled(preferences),
                cooldowns = (1..COOLDOWN_LEVELS).map { LearningCooldown.hours(it, preferences) },
            )
        }
    }

    override fun equals(other: Any?): Boolean = other is LibraryBackupDocument && other.format == format &&
        other.schemaVersion == schemaVersion && other.exportedAt == exportedAt && other.dictionary.contentEquals(dictionary) &&
        other.books == books && other.settings == settings && other.round == round && other.rounds == rounds &&
        other.activity == activity && other.wordExplanations == wordExplanations

    override fun hashCode(): Int = listOf(
        format,
        schemaVersion,
        exportedAt,
        dictionary.contentHashCode(),
        books,
        settings,
    ).hashCode()

    companion object {
        const val FORMAT = "foreign-language-learner.library"
        const val SCHEMA_VERSION = 1
    }
}
