package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Settings that belong to the device, not to a profile: the same keys as the iOS `UserDefaults` values with the
 * `interface.language.v1` and `account.*` names. Stored in `device.preferences_pb` next to the guest's data.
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

    companion object {
        const val FILE_NAME = "device.preferences_pb"
        val INTERFACE_LANGUAGE = stringPreferencesKey("interface.language.v1")
        val GUEST_TRANSFERRED = booleanPreferencesKey("account.guest-transferred.v1")
    }
}

/** The interface languages of the app; Russian is the default and the fallback for unknown values, as on iOS. */
object InterfaceLanguage {
    const val DEFAULT = "ru"
    val supported: List<String> = listOf("ru", "en", "pl")

    fun resolved(tag: String?): String = if (tag != null && tag in supported) tag else DEFAULT
}
