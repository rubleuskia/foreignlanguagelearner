package com.rubleuskia.foreignlanguagelearner.core.util

/**
 * The slice of `UserDefaults` the portable logic needs: learning cooldown overrides, listening
 * misses, the unfinished-round checkpoint and the active language. The Android data layer backs it
 * with `SharedPreferences`; tests and UI tests use [InMemoryPreferenceStore].
 */
interface PreferenceStore {
    fun string(key: String): String?
    fun double(key: String): Double?
    fun stringList(key: String): List<String>?
    fun bytes(key: String): ByteArray?
    fun boolean(key: String): Boolean?
    fun set(key: String, value: String)
    fun set(key: String, value: Boolean)
    fun set(key: String, value: Double)
    fun set(key: String, value: List<String>)
    fun set(key: String, value: ByteArray)
    fun remove(key: String)
}

class InMemoryPreferenceStore : PreferenceStore {
    private val values = LinkedHashMap<String, Any>()

    override fun string(key: String): String? = values[key] as? String
    override fun double(key: String): Double? = values[key] as? Double

    @Suppress("UNCHECKED_CAST")
    override fun stringList(key: String): List<String>? = values[key] as? List<String>
    override fun bytes(key: String): ByteArray? = values[key] as? ByteArray
    override fun boolean(key: String): Boolean? = values[key] as? Boolean

    override fun set(key: String, value: String) { values[key] = value }
    override fun set(key: String, value: Boolean) { values[key] = value }
    override fun set(key: String, value: Double) { values[key] = value }
    override fun set(key: String, value: List<String>) { values[key] = value.toList() }
    override fun set(key: String, value: ByteArray) { values[key] = value.copyOf() }
    override fun remove(key: String) { values.remove(key) }
}
