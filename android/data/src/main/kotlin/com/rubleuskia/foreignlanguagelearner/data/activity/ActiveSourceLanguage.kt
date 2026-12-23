package com.rubleuskia.foreignlanguagelearner.data.activity

import androidx.datastore.preferences.core.stringPreferencesKey
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** `source-language.active.v1` of the profile (`@AppStorage(SourceLanguage.activeKey)` on iOS); Polish until set. */
object ActiveSourceLanguage {
    const val DEFAULT = "pl"
    val key = stringPreferencesKey(SourceLanguage.ACTIVE_KEY)

    fun flow(settings: ProfileSettings): Flow<String> =
        settings.store.data.map { SourceLanguage.canonical(it[key] ?: DEFAULT) }.distinctUntilChanged()

    suspend fun current(settings: ProfileSettings): String = flow(settings).first()
}
