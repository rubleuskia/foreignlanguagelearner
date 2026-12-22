package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore
import kotlinx.coroutines.flow.first

/**
 * A profile DataStore as the `core` logic reads and writes it: a snapshot taken with [of], changed in memory by the
 * portable code (`Settings.apply`, `LearningRoundCheckpoint.replace`) and written back with [commit], which touches
 * only the keys that changed. A string list is kept as a DataStore string set; the keys `core` stores as lists are
 * identifier sets whose order does not matter.
 */
class PreferenceSnapshot private constructor(private val values: MutablePreferences) : PreferenceStore {
    private val changed = LinkedHashSet<Preferences.Key<*>>()
    private val removed = LinkedHashSet<Preferences.Key<*>>()

    override fun string(key: String): String? = values[stringPreferencesKey(key)]

    override fun double(key: String): Double? = values[doublePreferencesKey(key)]

    override fun stringList(key: String): List<String>? = values[stringSetPreferencesKey(key)]?.toList()

    override fun bytes(key: String): ByteArray? = values[byteArrayPreferencesKey(key)]

    override fun boolean(key: String): Boolean? = values[booleanPreferencesKey(key)]

    override fun set(key: String, value: String) = put(stringPreferencesKey(key), value)

    override fun set(key: String, value: Boolean) = put(booleanPreferencesKey(key), value)

    override fun set(key: String, value: Double) = put(doublePreferencesKey(key), value)

    override fun set(key: String, value: List<String>) = put(stringSetPreferencesKey(key), value.toSet())

    override fun set(key: String, value: ByteArray) = put(byteArrayPreferencesKey(key), value.copyOf())

    override fun remove(key: String) {
        for (typed in typedKeys(key)) {
            values.remove(typed)
            changed.remove(typed)
            removed.add(typed)
        }
    }

    private fun <T : Any> put(key: Preferences.Key<T>, value: T) {
        values[key] = value
        removed.remove(key)
        changed.add(key)
    }

    /** Writes the changed and removed keys to [store]; other keys keep whatever the store holds now. */
    suspend fun commit(store: DataStore<Preferences>) {
        if (changed.isEmpty() && removed.isEmpty()) return
        store.edit { target ->
            removed.forEach { target.remove(it) }
            changed.forEach { copy(it, target) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun copy(key: Preferences.Key<*>, target: MutablePreferences) {
        val typed = key as Preferences.Key<Any>
        target[typed] = values[typed] ?: return
    }

    private fun typedKeys(key: String): List<Preferences.Key<*>> = listOf(
        stringPreferencesKey(key),
        doublePreferencesKey(key),
        stringSetPreferencesKey(key),
        byteArrayPreferencesKey(key),
        booleanPreferencesKey(key),
    )

    companion object {
        suspend fun of(store: DataStore<Preferences>): PreferenceSnapshot =
            PreferenceSnapshot(store.data.first().toMutablePreferences())
    }
}
