package com.rubleuskia.foreignlanguagelearner.locale

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/** Applies the interface language to the process: the framework per-app locale on API 33+, AppCompat's below. */
object InterfaceLocale {
    fun apply(languageTag: String) {
        val wanted = LocaleListCompat.forLanguageTags(languageTag)
        if (AppCompatDelegate.getApplicationLocales() != wanted) AppCompatDelegate.setApplicationLocales(wanted)
    }
}
