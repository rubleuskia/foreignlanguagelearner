package com.rubleuskia.foreignlanguagelearner.data.learning

import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningCooldown
import com.rubleuskia.foreignlanguagelearner.data.settings.PreferenceSnapshot
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * The practice settings of a profile under the iOS keys: the cooldown hours of levels 1–3
 * (`learning.cooldown.level.N`, read by `LearningCooldown` through the [PreferenceSnapshot]) and the number of
 * cards that showed the swipe hint (`learning.swipe-hint.shown-count`).
 */
class PracticeSettings(private val settings: ProfileSettings) {
    /** The hours of levels 1–3, the defaults when unset, as `PracticeSettingsView.task` loads them. */
    val cooldownHours: Flow<List<Double>> = settings.store.data.map { preferences ->
        COOLDOWN_LEVELS.map { level -> preferences[doublePreferencesKey(LearningCooldown.settingKey(level))] ?: fallback(level) }
    }.distinctUntilChanged()

    suspend fun currentCooldownHours(): List<Double> = cooldownHours.first()

    /** Stores the three values; [parseCooldowns] validates the drafts first. */
    suspend fun saveCooldownHours(hours: List<Double>) {
        require(hours.size == COOLDOWN_LEVELS.count()) { "Three cooldown values expected" }
        settings.store.edit { preferences ->
            COOLDOWN_LEVELS.forEachIndexed { index, level ->
                preferences[doublePreferencesKey(LearningCooldown.settingKey(level))] = hours[index]
            }
        }
    }

    val swipeHintShownCount: Flow<Int> =
        settings.store.data.map { it[SWIPE_HINT_SHOWN_COUNT] ?: 0 }.distinctUntilChanged()

    suspend fun recordSwipeHintShown() {
        settings.store.edit { it[SWIPE_HINT_SHOWN_COUNT] = (it[SWIPE_HINT_SHOWN_COUNT] ?: 0) + 1 }
    }

    companion object {
        val COOLDOWN_LEVELS = 1..3

        /** The hint is shown on the first three revealed cards only (`LearningSwipeHint.limit`). */
        const val SWIPE_HINT_LIMIT = 3
        val SWIPE_HINT_SHOWN_COUNT = intPreferencesKey("learning.swipe-hint.shown-count")

        /** `PracticeSettingsView.cooldownValues`: a comma is a decimal separator; each value is finite and non-negative. */
        fun parseCooldowns(drafts: List<String>): List<Double>? {
            val values = drafts.mapNotNull { it.trim().replace(',', '.').toDoubleOrNull() }
            if (values.size != COOLDOWN_LEVELS.count() || values.any { !it.isFinite() || it < 0 }) return null
            return values
        }

        private fun fallback(level: Int): Double = LearningCooldown.hours(level)
    }
}
