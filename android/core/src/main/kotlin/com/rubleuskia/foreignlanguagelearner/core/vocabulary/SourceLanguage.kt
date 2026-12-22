package com.rubleuskia.foreignlanguagelearner.core.vocabulary

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import java.util.Locale

/**
 * A learnt language. Equality is by code; the display name depends on the interface language and is
 * computed on demand.
 */
data class SourceLanguage(val code: String) {
    val id: String get() = code

    val flag: String
        get() {
            val region = flagRegions[code] ?: return "🌐"
            val builder = StringBuilder()
            for (letter in region) builder.appendCodePoint(REGIONAL_INDICATOR_BASE + letter.code)
            return builder.toString()
        }

    /** `Locale.localizedString(forLanguageCode:)?.capitalized ?? code` for the given interface language. */
    fun name(interfaceLanguage: String): String = name(code, interfaceLanguage)

    fun flaggedName(interfaceLanguage: String): String = "$flag ${name(interfaceLanguage)}"

    companion object {
        val supportedCodes: List<String> = listOf("en", "fr", "es", "de", "it", "pl")
        val supported: List<SourceLanguage> get() = supportedCodes.map { SourceLanguage(it) }
        val polish: SourceLanguage get() = SourceLanguage("pl")
        const val ACTIVE_KEY = "source-language.active.v1"
        const val IMPORT_KEY = "source-language.new-book.v1"
        private const val REGIONAL_INDICATOR_BASE = 127397

        private val flagRegions = mapOf(
            "en" to "GB",
            "fr" to "FR",
            "es" to "ES",
            "de" to "DE",
            "it" to "IT",
            "pl" to "PL",
        )
        private val tagPattern = Regex("[a-z]{2,8}(?:-[a-z0-9]{1,8})*")

        /** Only supported base languages are collapsed. Historical unrelated tags keep their identity. */
        fun canonical(input: String): String {
            val tag = SwiftText.trimWhitespaceAndNewlines(input).replace("_", "-").lowercase(Locale.ROOT)
            if (!tagPattern.matches(tag)) return tag
            val base = tag.split("-").firstOrNull() ?: tag
            return if (supportedCodes.contains(base)) base else tag
        }

        fun isSupported(input: String): Boolean = supportedCodes.contains(canonical(input))

        fun groups(codes: List<String>): List<SourceLanguage> {
            val historical = codes.map {
                canonical(
                    it,
                )
            }.toSet().minus(supportedCodes.toSet()).filter { it.isNotEmpty() }.sorted()
            return supported + historical.map { SourceLanguage(it) }
        }

        /**
         * Filter choices come from books, including books without dictionary entries.
         * Orphan entries remain accessible when the library has no books at all.
         */
        fun filterGroups(bookCodes: List<String>, entryCodes: List<String>): List<SourceLanguage> {
            val codes = if (bookCodes.isEmpty()) entryCodes else bookCodes
            val present = codes.map { canonical(it) }.filter { it.isNotEmpty() }.toSet()
            return present.map { SourceLanguage(it) }.sortedWith(
                compareBy<SourceLanguage> { supportedCodes.indexOf(it.code).takeIf { index -> index >= 0 } ?: supportedCodes.size }
                    .thenBy { it.code },
            )
        }

        fun resolvedActive(current: String, available: List<SourceLanguage>): String {
            val code = canonical(current)
            return if (available.any { it.code == code }) code else available.firstOrNull()?.code ?: "pl"
        }

        /** `initializeActive`: the stored value wins, then the first book, then the import default, then Polish. */
        fun initialActive(codes: List<String>, stored: String?, importDefault: String?): String =
            stored ?: codes.firstOrNull()?.let { canonical(it) } ?: importDefault ?: "pl"

        fun name(code: String, interfaceLanguage: String): String {
            val display = Locale.forLanguageTag(code).getDisplayLanguage(Locale.forLanguageTag(interfaceLanguage))
            if (display.isEmpty() || display == code) return code
            return display.split(" ").joinToString(" ") { word ->
                word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
            }
        }
    }
}
