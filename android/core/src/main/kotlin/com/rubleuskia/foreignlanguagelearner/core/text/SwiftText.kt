package com.rubleuskia.foreignlanguagelearner.core.text

import java.text.Normalizer
import java.util.Locale

/**
 * Foundation and Swift string semantics that the portable formats depend on. The Kotlin standard
 * library's `trim`, `split` and `toDoubleOrNull` accept different characters and grammars, so the
 * ports call these helpers instead.
 */
object SwiftText {
    /** Unicode `White_Space`, what `Character.isWhitespace` tests on iOS. */
    fun isWhitespace(char: Char): Boolean = when (char) {
        '\u0009', '\u000A', '\u000B', '\u000C', '\u000D', '\u0020', '\u0085', '\u00A0', '\u1680',
        '\u2028', '\u2029', '\u202F', '\u205F', '\u3000',
        -> true
        in '\u2000'..'\u200A' -> true
        else -> false
    }

    private fun isNewline(char: Char): Boolean = char in '\u000A'..'\u000D' || char == '\u0085'

    /** `CharacterSet.whitespacesAndNewlines`: general category Z* plus U+000A–U+000D and U+0085. */
    fun isWhitespaceOrNewline(char: Char): Boolean = isNewline(char) || isSpaceSeparatorCategory(char)

    /** `CharacterSet.whitespaces`: general category Zs plus U+0009. */
    fun isWhitespaceOnly(
        char: Char,
    ): Boolean = char == '\u0009' || Character.getType(char) == Character.SPACE_SEPARATOR.toInt()

    private fun isSpaceSeparatorCategory(char: Char): Boolean = when (Character.getType(char)) {
        Character.SPACE_SEPARATOR.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt() -> true
        else -> false
    }

    /** `trimmingCharacters(in: .whitespacesAndNewlines)`. */
    fun trimWhitespaceAndNewlines(text: String): String = text.trim { isWhitespaceOrNewline(it) }

    /** `trimmingCharacters(in: .whitespaces)`. */
    fun trimWhitespace(text: String): String = text.trim { isWhitespaceOnly(it) }

    /**
     * `split(maxSplits:omittingEmptySubsequences:true, whereSeparator: \.isWhitespace)`, including the
     * way the remainder is kept once `maxSplits` pieces were produced.
     */
    fun splitOnWhitespace(text: String, maxSplits: Int = Int.MAX_VALUE): List<String> {
        val result = mutableListOf<String>()
        if (maxSplits == 0 || text.isEmpty()) {
            if (text.isNotEmpty()) result.add(text)
            return result
        }
        var start = 0
        var index = 0
        while (index < text.length) {
            if (isWhitespace(text[index])) {
                val appended = start != index
                if (appended) result.add(text.substring(start, index))
                index += 1
                start = index
                if (appended && result.size == maxSplits) break
                continue
            }
            index += 1
        }
        if (start != text.length) result.add(text.substring(start))
        return result
    }

    /** `components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }`. */
    fun splitOnWhitespaceOrNewlines(text: String): List<String> {
        val result = mutableListOf<String>()
        var start = 0
        for (index in text.indices) {
            if (!isWhitespaceOrNewline(text[index])) continue
            if (start != index) result.add(text.substring(start, index))
            start = index + 1
        }
        if (start != text.length) result.add(text.substring(start))
        return result
    }

    /** `split(whereSeparator: \.isWhitespace).joined(separator: " ")`. */
    fun collapseWhitespace(text: String): String = splitOnWhitespace(text).joinToString(" ")

    private val doublePattern = Regex(
        """[+-]?(?:(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?|inf(?:inity)?|nan)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * `Double(String)`: no surrounding whitespace, no trailing type suffix, but `inf`, `infinity` and
     * `nan` in any case. Hexadecimal floats are not accepted here.
     */
    fun parseDouble(text: String): Double? {
        if (!doublePattern.matches(text)) return null
        val lower = text.lowercase(Locale.ROOT)
        val negative = lower.startsWith("-")
        val body = lower.trimStart('+', '-')
        return when (body) {
            "nan" -> Double.NaN
            "inf", "infinity" -> if (negative) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
            else -> text.toDouble()
        }
    }

    /** `Int(String)`: an optional sign and decimal digits only. */
    fun parseInt(text: String): Int? = if (Regex("""[+-]?\d+""").matches(text)) text.toIntOrNull() else null

    fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    fun nfd(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)

    /**
     * `folding(options: .caseInsensitive, locale: en_US_POSIX)`: full case folding without the
     * final-sigma rule (`ß` → `ss`, `ﬁ` → `fi`, `İ` → `i̇`, every `Σ` → `σ`).
     */
    fun caseFold(text: String): String {
        val upper = text.uppercase(Locale.ROOT)
        val builder = StringBuilder(upper.length)
        var index = 0
        while (index < upper.length) {
            val codePoint = upper.codePointAt(index)
            builder.append(String(Character.toChars(codePoint)).lowercase(Locale.ROOT))
            index += Character.charCount(codePoint)
        }
        return builder.toString()
    }

    /**
     * `folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)`: case folding
     * followed by decomposition with every combining mark removed.
     */
    fun foldCaseAndDiacritics(text: String): String =
        nfd(
            caseFold(text),
        ).filterNot {
            Character.getType(it).let { type ->
                type == Character.NON_SPACING_MARK.toInt() ||
                    type == Character.COMBINING_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()
            }
        }

    /**
     * `URL(fileURLWithPath: path).pathExtension`: the part of the last component after its last dot,
     * empty for dot-files, trailing dots and extensions containing a space.
     */
    fun pathExtension(path: String): String {
        val component = path.substringAfterLast('/')
        val dot = component.lastIndexOf('.')
        if (dot <= 0) return ""
        val extension = component.substring(dot + 1)
        return if (extension.isEmpty() || extension.contains(' ')) "" else extension
    }

    /** `CharacterSet.alphanumerics`: letters, marks and numbers. */
    fun isAlphanumeric(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
        Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
        Character.OTHER_LETTER, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
        Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
        -> true
        else -> false
    }

    fun containsAlphanumeric(text: String): Boolean = text.codePoints().anyMatch { isAlphanumeric(it) }

    /** `String.unicodeScalars.count`. */
    fun scalarCount(text: String): Int = text.codePointCount(0, text.length)
}
