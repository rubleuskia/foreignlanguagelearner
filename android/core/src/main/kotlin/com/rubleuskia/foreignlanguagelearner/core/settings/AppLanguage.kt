package com.rubleuskia.foreignlanguagelearner.core.settings

/** The interface language preference; iOS `AppLanguage` without the process-argument overrides. */
object AppLanguage {
    const val KEY = "interface.language.v1"
    val supported: List<String> = listOf("ru", "en", "pl")

    fun resolved(value: String?): String = if (value != null && value in supported) value else "ru"
}
