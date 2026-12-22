package com.rubleuskia.foreignlanguagelearner.network.translation

/**
 * Whether the learner switched cloud analysis on (`ContextAnalysisSettings.isCloudAnalysisEnabled` of the active
 * profile). The profile store lives above this module, so the app binds the implementation.
 */
fun interface CloudAnalysisAvailability {
    fun isEnabled(): Boolean
}
