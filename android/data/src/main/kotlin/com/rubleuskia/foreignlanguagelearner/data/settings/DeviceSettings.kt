package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.settings.ContextAnalysisSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Settings that belong to the device, not to a profile: the same keys as the iOS `UserDefaults` values with the
 * `interface.language.v1`, `account.*` and `contextAnalysis.*` names. Stored in `device.preferences_pb` next to the
 * guest's data.
 */
class DeviceSettings(private val store: DataStore<Preferences>) {
    val interfaceLanguage: Flow<String> = store.data.map { InterfaceLanguage.resolved(it[INTERFACE_LANGUAGE]) }

    suspend fun setInterfaceLanguage(tag: String) {
        store.edit { it[INTERFACE_LANGUAGE] = InterfaceLanguage.resolved(tag) }
    }

    suspend fun isGuestTransferred(): Boolean = store.data.first()[GUEST_TRANSFERRED] ?: false

    suspend fun markGuestTransferred() {
        store.edit { it[GUEST_TRANSFERRED] = true }
    }

    /**
     * The signed-in profile whose data is on screen (`account.active-profile.v1`, the JSON of the iOS `AccountProfile`);
     * null while the guest is active. A value that does not decode counts as the guest, as on iOS.
     */
    val activeProfile: Flow<AccountProfile?> = store.data.map { preferences ->
        preferences[ACTIVE_PROFILE]?.let(StoredProfile::decode)?.toProfile()
    }

    suspend fun setActiveProfile(profile: AccountProfile?) {
        store.edit { preferences ->
            if (profile == null || profile.isGuest) {
                preferences.remove(ACTIVE_PROFILE)
            } else {
                preferences[ACTIVE_PROFILE] = StoredProfile.encode(profile)
            }
        }
    }

    /**
     * "Enable cloud analysis" (`contextAnalysis.cloudEnabled`): on iOS the key lives in the standard defaults and
     * is not among the profile-scoped prefixes, so it is a device setting here too.
     */
    val isCloudAnalysisEnabled: Flow<Boolean> = store.data.map { it[CLOUD_ANALYSIS_ENABLED] ?: false }

    suspend fun setCloudAnalysisEnabled(enabled: Boolean) {
        store.edit { it[CLOUD_ANALYSIS_ENABLED] = enabled }
    }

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
        val CLOUD_ANALYSIS_ENABLED = booleanPreferencesKey(ContextAnalysisSettings.CLOUD_ANALYSIS_ENABLED_KEY)
    }
}

/** The interface languages of the app; Russian is the default and the fallback for unknown values, as on iOS. */
object InterfaceLanguage {
    const val DEFAULT = "ru"
    val supported: List<String> = listOf("ru", "en", "pl")

    fun resolved(tag: String?): String = if (tag != null && tag in supported) tag else DEFAULT
}
