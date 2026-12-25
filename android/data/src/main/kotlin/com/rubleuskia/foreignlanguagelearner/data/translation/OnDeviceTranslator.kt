package com.rubleuskia.foreignlanguagelearner.data.translation

/** `LanguageAvailability.Status` of Apple Translation: the pair is installed, downloadable, or not offered at all. */
enum class LanguageAvailability { INSTALLED, SUPPORTED, UNSUPPORTED }

/**
 * Why an on-device translation did not happen. `code` is what the dictionary entry stores in `translationErrorCode`,
 * so the Dictionary can explain the failure. It is about this device: a backup leaves it out.
 */
class TranslationUnavailable(val reason: Reason, message: String? = null, cause: Throwable? = null) :
    Exception(message ?: reason.code, cause) {
    enum class Reason(val code: String) {
        /** The language pack is not downloaded; the entry goes back to `needsDownload`. */
        MODEL_MISSING("modelMissing"),

        /** No Google Play services on this device: on-device translation cannot work at all. */
        PLAY_SERVICES_UNAVAILABLE("playServicesUnavailable"),

        /** The download needs a network the current conditions do not allow. */
        NETWORK("networkUnavailable"),

        UNSUPPORTED_PAIR("unsupportedLanguagePair"),

        EMPTY_RESULT("emptyResult"),

        FAILED("translationFailed"),
    }
}

/**
 * On-device translation as the coordinators see it, the Android counterpart of `TranslationSession` plus
 * `LanguageAvailability`. The app binds the ML Kit implementation; tests bind a fake.
 */
interface OnDeviceTranslator {
    suspend fun availability(sourceLanguage: String, targetLanguage: String): LanguageAvailability

    /** The translated text; throws [TranslationUnavailable] when the pair is not ready or the engine fails. */
    suspend fun translate(text: String, sourceLanguage: String, targetLanguage: String): String

    /**
     * Downloads the language packs of the pair. Wi-Fi only by default, as `DownloadConditions.requireWifi()`;
     * [allowCellular] is the explicit user choice of the download screen.
     */
    suspend fun downloadModel(sourceLanguage: String, targetLanguage: String, allowCellular: Boolean = false)
}
