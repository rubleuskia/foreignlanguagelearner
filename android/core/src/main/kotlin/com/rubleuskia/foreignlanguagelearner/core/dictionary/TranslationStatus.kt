package com.rubleuskia.foreignlanguagelearner.core.dictionary

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `TranslationStatus` of a dictionary entry; the raw values are stored and exported. */
@Serializable
enum class TranslationStatus(val rawValue: String) {
    @SerialName("pending")
    PENDING("pending"),

    @SerialName("translating")
    TRANSLATING("translating"),

    @SerialName("needsDownload")
    NEEDS_DOWNLOAD("needsDownload"),

    @SerialName("ready")
    READY("ready"),

    @SerialName("failed")
    FAILED("failed"),

    @SerialName("unsupported")
    UNSUPPORTED("unsupported"),
    ;

    companion object {
        fun fromRawValue(rawValue: String): TranslationStatus? = entries.firstOrNull { it.rawValue == rawValue }
    }
}
