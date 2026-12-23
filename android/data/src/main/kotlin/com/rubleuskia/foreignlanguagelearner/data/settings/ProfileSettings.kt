package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * How the reader shows a chapter, the values behind the "Aa" menu. The first three keys are the iOS
 * `@AppStorage` names (captured into `ProfileDefaults.plist` with the profile); the rest exist only on
 * Android: iOS keeps auto-translation per session, reads "differentiate without colour" from the system
 * accessibility settings and always starts a chapter following the audio.
 */
data class ReaderSettings(
    val fontScale: Double = DEFAULT_FONT_SCALE,
    /** `pages` or `vertical`; the reader module maps the raw value. */
    val textLayout: String = LAYOUT_PAGES,
    val showsNewWords: Boolean = true,
    val autoTranslate: Boolean = false,
    val differentiateWithoutColor: Boolean = false,
    val followAudio: Boolean = true,
) {
    companion object {
        const val DEFAULT_FONT_SCALE = 1.0
        const val LAYOUT_PAGES = "pages"
        const val LAYOUT_VERTICAL = "vertical"
    }
}

/**
 * Settings that belong to one profile (`source-language.*`, `learning.*`, `onboarding.*`, `reader.*` on iOS),
 * stored in `ProfileDefaults.preferences_pb` inside the profile's own root so they move with the guest's data.
 * The typed accessors arrive with the features that need them.
 */
class ProfileSettings(val store: DataStore<Preferences>) {
    val reader: Flow<ReaderSettings> = store.data.map { preferences ->
        ReaderSettings(
            fontScale = preferences[READER_FONT_SCALE] ?: ReaderSettings.DEFAULT_FONT_SCALE,
            textLayout = preferences[READER_TEXT_LAYOUT] ?: ReaderSettings.LAYOUT_PAGES,
            showsNewWords = preferences[READER_HIGHLIGHT_NEW_WORDS] ?: true,
            autoTranslate = preferences[READER_AUTO_TRANSLATE] ?: false,
            differentiateWithoutColor = preferences[READER_DIFFERENTIATE_WITHOUT_COLOR] ?: false,
            followAudio = preferences[READER_FOLLOW_AUDIO] ?: true,
        )
    }.distinctUntilChanged()

    suspend fun setReaderFontScale(value: Double) = store.edit { it[READER_FONT_SCALE] = value }

    suspend fun setReaderTextLayout(value: String) = store.edit { it[READER_TEXT_LAYOUT] = value }

    suspend fun setReaderShowsNewWords(value: Boolean) = store.edit { it[READER_HIGHLIGHT_NEW_WORDS] = value }

    suspend fun setReaderAutoTranslate(value: Boolean) = store.edit { it[READER_AUTO_TRANSLATE] = value }

    suspend fun setReaderDifferentiateWithoutColor(value: Boolean) =
        store.edit { it[READER_DIFFERENTIATE_WITHOUT_COLOR] = value }

    suspend fun setReaderFollowAudio(value: Boolean) = store.edit { it[READER_FOLLOW_AUDIO] = value }

    companion object {
        val READER_FONT_SCALE = doublePreferencesKey("reader.font-scale")
        val READER_TEXT_LAYOUT = stringPreferencesKey("reader.text-layout")
        val READER_HIGHLIGHT_NEW_WORDS = booleanPreferencesKey("reader.highlight-new-words")
        val READER_AUTO_TRANSLATE = booleanPreferencesKey("reader.auto-translate")
        val READER_DIFFERENTIATE_WITHOUT_COLOR = booleanPreferencesKey("reader.differentiate-without-color")
        val READER_FOLLOW_AUDIO = booleanPreferencesKey("reader.follow-audio")
    }
}
