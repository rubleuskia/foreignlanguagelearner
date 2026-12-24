package com.rubleuskia.foreignlanguagelearner.core.learning

import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.util.UUID

/** Local checkpoint of unfinished rounds per language; word levels are saved separately on every accepted answer. */
object LearningRoundCheckpoint {
    const val KEY = "learning.unfinished-round.v1"
    const val RECOVERY_KEY = "learning.unfinished-round.recovery"
    const val MESSAGE_LEGACY_MIXED =
        "An older unfinished round could not be resumed because its phrases are missing or use different source languages. " +
            "Your saved learning levels are unchanged."
    const val MESSAGE_UNREADABLE = "The unfinished round was unreadable. Your saved learning levels are unchanged."
    const val MESSAGE_CHANGED = "The unfinished round could not be resumed because its phrases changed. " +
        "Your saved learning levels are unchanged."
    private const val DEFAULT_LANGUAGE = "pl"

    private val roundsSerializer = MapSerializer(String.serializer(), LearningRoundState.serializer())

    fun all(preferences: PreferenceStore): Map<String, LearningRoundState> {
        val data = preferences.bytes(KEY) ?: return emptyMap()
        return decodeRounds(data) ?: emptyMap()
    }

    /** The round of the active language, or a resumable legacy single-round checkpoint. */
    fun load(preferences: PreferenceStore): LearningRoundState? {
        val data = preferences.bytes(KEY) ?: return null
        decodeLegacy(data)?.takeIf { it.canResume }?.let { return it }
        return all(preferences)[preferences.string(SourceLanguage.ACTIVE_KEY) ?: DEFAULT_LANGUAGE]
    }

    fun validated(round: LearningRoundState, entries: List<LearningEntry>): LearningRoundState? =
        validated(round, entries.associate { it.id to it.sourceLanguageCode })

    /**
     * The round to go on with: a phrase that is no longer in the dictionary leaves it, also with the only answer given
     * so far. `null` when no phrase is left to ask or the phrases have different languages.
     */
    fun validated(round: LearningRoundState, languagesByID: Map<UUID, String>): LearningRoundState? {
        if (!round.canResume) return null
        val present = round.keeping(languagesByID.keys)
        val languages = present.selectedIDs.mapNotNull(languagesByID::get).map(SourceLanguage::canonical).toSet()
        val language = languages.singleOrNull() ?: return null
        if (present.isComplete) return null
        if (round.sourceLanguage != null && round.sourceLanguage != language) return null
        return present.copy(sourceLanguage = language)
    }

    /** Pure view query; migration/repair is deferred until session setup. */
    fun peek(language: String, entries: List<LearningEntry>, preferences: PreferenceStore): LearningRoundState? {
        val code = SourceLanguage.canonical(language)
        val candidate = preferences.bytes(KEY)?.let(::decodeLegacy) ?: all(preferences)[code] ?: return null
        val valid = validated(candidate, entries) ?: return null
        return valid.takeIf { it.sourceLanguage == code }
    }

    fun load(language: String, entries: List<LearningEntry>, preferences: PreferenceStore): LearningRoundState? {
        val rounds = all(preferences).toMutableMap()
        val data = preferences.bytes(KEY)
        val legacy = data?.let(::decodeLegacy)
        if (legacy != null) {
            val valid = validated(legacy, entries)
            val code = valid?.sourceLanguage
            if (valid != null && code != null) {
                rounds[code] = valid
            } else {
                preferences.set(RECOVERY_KEY, MESSAGE_LEGACY_MIXED)
            }
            replace(rounds, preferences)
        }
        if (data != null && data.isNotEmpty() && decodeRounds(data) == null && legacy == null) {
            preferences.set(RECOVERY_KEY, MESSAGE_UNREADABLE)
            replace(rounds, preferences)
        }
        val code = SourceLanguage.canonical(language)
        val round = rounds[code] ?: return null
        val valid = validated(round, entries)
        if (valid == null || valid.sourceLanguage != code) {
            preferences.set(RECOVERY_KEY, MESSAGE_CHANGED)
            rounds.remove(code)
            replace(rounds, preferences)
            return null
        }
        return valid
    }

    fun replace(rounds: Map<String, LearningRoundState>, preferences: PreferenceStore) {
        preferences.set(KEY, SwiftJson.encodeToBytes(roundsSerializer, rounds, SwiftJson.Format.compact))
    }

    /** Stores a resumable round under its language, or clears that language's checkpoint. */
    fun save(round: LearningRoundState?, language: String? = null, preferences: PreferenceStore) {
        val rounds = all(preferences).toMutableMap()
        val code = SourceLanguage.canonical(
            language ?: round?.sourceLanguage ?: preferences.string(SourceLanguage.ACTIVE_KEY) ?: DEFAULT_LANGUAGE,
        )
        if (round != null && round.canResume) rounds[code] = round else rounds.remove(code)
        replace(rounds, preferences)
    }

    private fun decodeRounds(data: ByteArray): Map<String, LearningRoundState>? = runCatching {
        SwiftJson.decode(roundsSerializer, data)
    }.getOrNull()

    private fun decodeLegacy(data: ByteArray): LearningRoundState? = runCatching {
        SwiftJson.decode(LearningRoundState.serializer(), data)
    }.getOrNull()
}
