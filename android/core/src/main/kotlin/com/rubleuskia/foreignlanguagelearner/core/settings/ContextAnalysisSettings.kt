package com.rubleuskia.foreignlanguagelearner.core.settings

import com.rubleuskia.foreignlanguagelearner.core.util.PreferenceStore

object ContextAnalysisSettings {
    const val CLOUD_ANALYSIS_ENABLED_KEY = "contextAnalysis.cloudEnabled"

    fun isCloudAnalysisEnabled(preferences: PreferenceStore): Boolean = preferences.boolean(CLOUD_ANALYSIS_ENABLED_KEY) ?: false

    fun setCloudAnalysisEnabled(enabled: Boolean, preferences: PreferenceStore) = preferences.set(
        CLOUD_ANALYSIS_ENABLED_KEY,
        enabled,
    )
}
