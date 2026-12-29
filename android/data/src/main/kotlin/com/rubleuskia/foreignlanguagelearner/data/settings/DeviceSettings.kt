package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.settings.ContextAnalysisSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID

/**
 * How the reader shows a chapter, the values behind the "Aa" menu. The `reader.font-scale`, `reader.text-layout`,
 * `reader.highlight-new-words` and `reader.parallel-text.*` keys are the iOS `@AppStorage` names, device-wide on
 * iOS too (`ProfileStorage.prefixes` leaves `reader.*` out); "differentiate without colour" exists only on
 * Android: iOS reads it from the system accessibility settings. The parallel text mode itself is per book:
 * [DeviceSettings.parallelTextMode].
 */
data class ReaderSettings(
    val fontScale: Double = DEFAULT_FONT_SCALE,
    /** `pages` or `vertical`; the reader module maps the raw value. */
    val textLayout: String = LAYOUT_PAGES,
    val showsNewWords: Boolean = true,
    val differentiateWithoutColor: Boolean = false,
    /** "Only sentences with new words" (`reader.parallel-text.only-new-words`, `docs/PARALLEL_TEXT.md` §1). */
    val parallelTextOnlyNewWords: Boolean = true,
    /** "Audio first" (`reader.parallel-text.audio-first`). */
    val parallelTextAudioFirst: Boolean = true,
    /** "Translate ahead" (`reader.parallel-text.prefetch`). */
    val parallelTextPrefetch: Boolean = false,
) {
    companion object {
        const val DEFAULT_FONT_SCALE = 1.0
        const val LAYOUT_PAGES = "pages"
        const val LAYOUT_VERTICAL = "vertical"
    }
}

/**
 * Settings that belong to the device, not to a profile: the same keys as the iOS `UserDefaults` values with the
 * `interface.language.v1`, `account.*` and `reader.*` names, and every profile's own consent to cloud analysis. Stored in
 * `device.preferences_pb` next to the guest's data.
 */
class DeviceSettings(
    private val store: DataStore<Preferences>,
    /** The languages of the device in the learner's order; they decide the interface language until one is chosen. */
    private val deviceLanguages: () -> List<String> = { emptyList() },
) {
    val reader: Flow<ReaderSettings> = store.data.map { preferences ->
        ReaderSettings(
            fontScale = preferences[READER_FONT_SCALE] ?: ReaderSettings.DEFAULT_FONT_SCALE,
            textLayout = preferences[READER_TEXT_LAYOUT] ?: ReaderSettings.LAYOUT_PAGES,
            showsNewWords = preferences[READER_HIGHLIGHT_NEW_WORDS] ?: true,
            differentiateWithoutColor = preferences[READER_DIFFERENTIATE_WITHOUT_COLOR] ?: false,
            parallelTextOnlyNewWords = preferences[READER_PARALLEL_TEXT_ONLY_NEW_WORDS] ?: true,
            parallelTextAudioFirst = preferences[READER_PARALLEL_TEXT_AUDIO_FIRST] ?: true,
            parallelTextPrefetch = preferences[READER_PARALLEL_TEXT_PREFETCH] ?: false,
        )
    }.distinctUntilChanged()

    /** The parallel text mode of one book (`reader.parallel-text.<item UUID>`), `off` until the reader chooses. */
    fun parallelTextMode(itemID: UUID): Flow<ParallelTextMode> =
        store.data.map { ParallelTextMode.from(it[parallelTextModeKey(itemID)]) }.distinctUntilChanged()

    /** `ParallelTextSettings.setMode` on iOS: "off" is the absence of the key, not a value. */
    suspend fun setParallelTextMode(itemID: UUID, mode: ParallelTextMode) = store.edit {
        val key = parallelTextModeKey(itemID)
        if (mode == ParallelTextMode.OFF) it.remove(key) else it[key] = mode.rawValue
    }

    suspend fun setParallelTextOnlyNewWords(value: Boolean) = store.edit { it[READER_PARALLEL_TEXT_ONLY_NEW_WORDS] = value }

    suspend fun setParallelTextAudioFirst(value: Boolean) = store.edit { it[READER_PARALLEL_TEXT_AUDIO_FIRST] = value }

    suspend fun setParallelTextPrefetch(value: Boolean) = store.edit { it[READER_PARALLEL_TEXT_PREFETCH] = value }

    suspend fun setReaderFontScale(value: Double) = store.edit { it[READER_FONT_SCALE] = value }

    suspend fun setReaderTextLayout(value: String) = store.edit { it[READER_TEXT_LAYOUT] = value }

    suspend fun setReaderShowsNewWords(value: Boolean) = store.edit { it[READER_HIGHLIGHT_NEW_WORDS] = value }

    suspend fun setReaderDifferentiateWithoutColor(value: Boolean) =
        store.edit { it[READER_DIFFERENTIATE_WITHOUT_COLOR] = value }

    val interfaceLanguage: Flow<String> = store.data.map {
        InterfaceLanguage.resolved(it[INTERFACE_LANGUAGE], deviceLanguages())
    }

    suspend fun setInterfaceLanguage(tag: String) {
        store.edit { it[INTERFACE_LANGUAGE] = InterfaceLanguage.resolved(tag, deviceLanguages()) }
    }

    suspend fun isGuestTransferred(): Boolean = store.data.first()[GUEST_TRANSFERRED] ?: false

    /** The guest's data became an account's. The account starts without the guest's consent, which ends here. */
    suspend fun markGuestTransferred() {
        store.edit {
            it[GUEST_TRANSFERRED] = true
            it.remove(cloudAnalysisKey(AccountProfile.guest.id))
        }
    }

    /**
     * The signed-in profile whose data is on screen (`account.active-profile.v1`, the JSON of the iOS `AccountProfile`);
     * null while the guest is active. A value that does not decode counts as the guest, as on iOS.
     */
    val activeProfile: Flow<AccountProfile?> = store.data.map { preferences ->
        preferences[ACTIVE_PROFILE]?.let(StoredProfile::decode)?.toProfile()
    }

    /** An account that is opened again keeps the files that were still to be deleted. */
    suspend fun setActiveProfile(profile: AccountProfile?) {
        store.edit { preferences ->
            if (profile == null || profile.isGuest) {
                preferences.remove(ACTIVE_PROFILE)
            } else {
                preferences[ACTIVE_PROFILE] = StoredProfile.encode(profile)
                preferences.setFilesToDelete(preferences[FILES_TO_DELETE].orEmpty() - profile.id)
            }
        }
    }

    /**
     * Removes the active profile [id]: the guest becomes active, the profile's consent is forgotten and its files are due for
     * deletion. One write, so an app that ends right after it still deletes the files at the next launch.
     */
    suspend fun removeActiveProfile(id: String) {
        store.edit {
            it.remove(ACTIVE_PROFILE)
            it.remove(cloudAnalysisKey(id))
            it.setFilesToDelete(it[FILES_TO_DELETE].orEmpty() + id)
        }
    }

    /** The removed profiles whose files are still on this device (`account.files-to-delete.v1`, as on iOS). */
    suspend fun profilesWithFilesToDelete(): Set<String> = store.data.first()[FILES_TO_DELETE].orEmpty()

    suspend fun markFilesDeleted(id: String) {
        store.edit { it.setFilesToDelete(it[FILES_TO_DELETE].orEmpty() - id) }
    }

    private fun MutablePreferences.setFilesToDelete(ids: Set<String>) {
        if (ids.isEmpty()) remove(FILES_TO_DELETE) else this[FILES_TO_DELETE] = ids
    }

    /**
     * "Enable cloud analysis" of the profile on screen (`contextAnalysis.cloudEnabled.<profile id>`): each account has its
     * own consent, off at first. It is kept next to the active profile, so both change in one write and a request never
     * sees the consent of the previous account.
     */
    val isCloudAnalysisEnabled: Flow<Boolean> =
        store.data.map { it[cloudAnalysisKey(activeProfileID(it))] ?: false }.distinctUntilChanged()

    suspend fun setCloudAnalysisEnabled(enabled: Boolean) {
        store.edit { it[cloudAnalysisKey(activeProfileID(it))] = enabled }
    }

    private fun activeProfileID(preferences: Preferences): String =
        (preferences[ACTIVE_PROFILE]?.let(StoredProfile::decode)?.toProfile() ?: AccountProfile.guest).id

    /** The iOS `Codable` form of `AccountProfile`: `provider` is the lower-case raw value. */
    @Serializable
    private data class StoredProfile(
        val id: String,
        val provider: String,
        val email: String? = null,
        val name: String? = null,
    ) {
        fun toProfile(): AccountProfile? {
            val kind = when (provider) {
                "guest" -> AccountProfile.Provider.GUEST
                "google" -> AccountProfile.Provider.GOOGLE
                "apple" -> AccountProfile.Provider.APPLE
                else -> return null
            }
            return AccountProfile(id = id, provider = kind, email = email, name = name).takeUnless { it.isGuest }
        }

        companion object {
            private val json = Json {
                ignoreUnknownKeys = true
                explicitNulls = false
            }

            fun encode(profile: AccountProfile): String = json.encodeToString(
                serializer(),
                StoredProfile(profile.id, profile.provider.name.lowercase(), profile.email, profile.name),
            )

            fun decode(text: String): StoredProfile? = try {
                json.decodeFromString(serializer(), text)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    companion object {
        const val FILE_NAME = "device.preferences_pb"
        val INTERFACE_LANGUAGE = stringPreferencesKey("interface.language.v1")
        val GUEST_TRANSFERRED = booleanPreferencesKey("account.guest-transferred.v1")
        val ACTIVE_PROFILE = stringPreferencesKey("account.active-profile.v1")
        val FILES_TO_DELETE = stringSetPreferencesKey("account.files-to-delete.v1")
        val READER_FONT_SCALE = doublePreferencesKey("reader.font-scale")
        val READER_TEXT_LAYOUT = stringPreferencesKey("reader.text-layout")
        val READER_HIGHLIGHT_NEW_WORDS = booleanPreferencesKey("reader.highlight-new-words")
        val READER_DIFFERENTIATE_WITHOUT_COLOR = booleanPreferencesKey("reader.differentiate-without-color")
        val READER_PARALLEL_TEXT_ONLY_NEW_WORDS = booleanPreferencesKey("reader.parallel-text.only-new-words")
        val READER_PARALLEL_TEXT_AUDIO_FIRST = booleanPreferencesKey("reader.parallel-text.audio-first")
        val READER_PARALLEL_TEXT_PREFETCH = booleanPreferencesKey("reader.parallel-text.prefetch")

        fun cloudAnalysisKey(profileID: String) =
            booleanPreferencesKey("${ContextAnalysisSettings.CLOUD_ANALYSIS_ENABLED_KEY}.$profileID")

        /** `reader.parallel-text.<item UUID>`: the mode of one book; the UUID upper-case, as `uuidString` on iOS. */
        fun parallelTextModeKey(itemID: UUID) =
            stringPreferencesKey("reader.parallel-text.${itemID.toString().uppercase()}")
    }
}

/** The interface languages of the app; Russian is the default and the fallback for unknown values, as on iOS. */
object InterfaceLanguage {
    const val DEFAULT = "ru"
    val supported: List<String> = listOf("ru", "en", "pl")

    /** The stored choice; without one, the first supported language of the device, else Russian. */
    fun resolved(tag: String?, deviceLanguages: List<String> = emptyList()): String =
        tag?.takeIf { it in supported }
            ?: deviceLanguages.map { Locale.forLanguageTag(it).language }.firstOrNull { it in supported }
            ?: DEFAULT
}
