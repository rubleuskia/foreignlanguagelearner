package com.rubleuskia.foreignlanguagelearner.core.json

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/**
 * The bytes Swift's `JSONEncoder` and `JSONDecoder` produce and accept, so the portable formats
 * (dictionary, backup, manifest, timing sidecars, checkpoints) round-trip without a diff.
 *
 * Encoding goes through a `JsonElement` tree: that is the only place `core` touches untyped JSON,
 * and only to write it with Swift's key order, number format, escaping and indentation.
 */
object SwiftJson {
    /** `JSONEncoder.OutputFormatting` plus the explicit-null choice of the format. */
    data class Format(
        val prettyPrinted: Boolean = false,
        val sortedKeys: Boolean = false,
        val escapesSlashes: Boolean = true,
        val explicitNulls: Boolean = false,
    ) {
        companion object {
            /** `[.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]`. */
            val portable = Format(prettyPrinted = true, sortedKeys = true, escapesSlashes = false)

            /** `JSONEncoder()` with no options: compact, declaration order, escaped slashes. */
            val compact = Format()
        }
    }

    /** `JSONDecoder()`: unknown keys are ignored, absent optionals and explicit `null` both decode to `null`. */
    val decoder: Json = Json {
        explicitNulls = false
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** For formats whose iOS reader rejects unknown keys itself (the book manifest). */
    val strictDecoder: Json = Json {
        explicitNulls = false
        ignoreUnknownKeys = false
        encodeDefaults = true
    }

    private val treeWithoutNulls: Json = Json {
        explicitNulls = false
        encodeDefaults = true
    }

    private val treeWithNulls: Json = Json {
        explicitNulls = true
        encodeDefaults = true
    }

    fun <T> decode(deserializer: DeserializationStrategy<T>, text: String, strict: Boolean = false): T =
        (if (strict) strictDecoder else decoder).decodeFromString(deserializer, text)

    fun <T> decode(deserializer: DeserializationStrategy<T>, bytes: ByteArray, strict: Boolean = false): T =
        decode(deserializer, bytes.toString(Charsets.UTF_8), strict)

    fun <T> encode(serializer: SerializationStrategy<T>, value: T, format: Format = Format.portable): String {
        val tree = (if (format.explicitNulls) treeWithNulls else treeWithoutNulls).encodeToJsonElement(
            serializer,
            value,
        )
        val builder = StringBuilder()
        write(tree, format, 0, builder)
        return builder.toString()
    }

    fun <T> encodeToBytes(serializer: SerializationStrategy<T>, value: T, format: Format = Format.portable): ByteArray =
        encode(serializer, value, format).toByteArray(Charsets.UTF_8)

    private fun write(element: JsonElement, format: Format, depth: Int, out: StringBuilder) {
        when (element) {
            is JsonNull -> out.append("null")
            is JsonPrimitive -> if (element.isString) {
                writeString(
                    element.content,
                    format,
                    out,
                )
            } else {
                writeNumberOrBoolean(element.content, out)
            }
            is JsonArray -> writeArray(element, format, depth, out)
            is JsonObject -> writeObject(element, format, depth, out)
        }
    }

    private fun writeArray(array: JsonArray, format: Format, depth: Int, out: StringBuilder) {
        out.append('[')
        if (format.prettyPrinted) {
            out.append('\n')
            if (array.isEmpty()) out.append('\n')
        }
        array.forEachIndexed { index, item ->
            if (index > 0) out.append(if (format.prettyPrinted) ",\n" else ",")
            if (format.prettyPrinted) indent(depth + 1, out)
            write(item, format, depth + 1, out)
        }
        if (format.prettyPrinted) {
            if (array.isNotEmpty()) out.append('\n')
            indent(depth, out)
        }
        out.append(']')
    }

    private fun writeObject(obj: JsonObject, format: Format, depth: Int, out: StringBuilder) {
        out.append('{')
        if (format.prettyPrinted) {
            out.append('\n')
            if (obj.isEmpty()) out.append('\n')
        }
        val keys = if (format.sortedKeys) obj.keys.sortedWith(SWIFT_KEY_ORDER) else obj.keys.toList()
        keys.forEachIndexed { index, key ->
            if (index > 0) out.append(if (format.prettyPrinted) ",\n" else ",")
            if (format.prettyPrinted) indent(depth + 1, out)
            writeString(key, format, out)
            out.append(if (format.prettyPrinted) " : " else ":")
            write(obj.getValue(key), format, depth + 1, out)
        }
        if (format.prettyPrinted) {
            if (obj.isNotEmpty()) out.append('\n')
            indent(depth, out)
        }
        out.append('}')
    }

    private fun indent(depth: Int, out: StringBuilder) {
        repeat(depth) { out.append("  ") }
    }

    private fun writeNumberOrBoolean(content: String, out: StringBuilder) {
        if (content == "true" || content == "false") {
            out.append(content)
        } else if (content.any { it == '.' || it == 'e' || it == 'E' }) {
            out.append(SwiftNumber.format(content.toDouble()))
        } else {
            out.append(content)
        }
    }

    private fun writeString(text: String, format: Format, out: StringBuilder) {
        out.append('"')
        for (char in text) {
            when (char) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '/' -> out.append(if (format.escapesSlashes) "\\/" else "/")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (char < ' ') {
                    out.append(
                        String.format(Locale.ROOT, "\\u%04x", char.code),
                    )
                } else {
                    out.append(char)
                }
            }
        }
        out.append('"')
    }

    /** `.sortedKeys` orders by Unicode scalar value, which for the ASCII keys of our formats is byte order. */
    private val SWIFT_KEY_ORDER: Comparator<String> = Comparator { left, right -> compareByCodePoints(left, right) }

    fun compareByCodePoints(left: String, right: String): Int {
        var l = 0
        var r = 0
        while (l < left.length && r < right.length) {
            val lc = left.codePointAt(l)
            val rc = right.codePointAt(r)
            if (lc != rc) return lc.compareTo(rc)
            l += Character.charCount(lc)
            r += Character.charCount(rc)
        }
        return (left.length - l).compareTo(right.length - r)
    }
}

/** `Double.description` as Swift's JSON writer uses it: shortest round-trip digits, `2` for `2.0`, `1e-05`, `1e+16`. */
object SwiftNumber {
    private const val MAXIMUM_SIGNIFICANT_DIGITS = 17
    private const val EXPONENT_LOWER = -4
    private const val EXPONENT_UPPER = 16

    fun format(value: Double): String {
        require(value.isFinite()) { "JSON cannot represent $value" }
        if (value == 0.0) return if (1.0 / value < 0) "-0" else "0"
        val negative = value < 0
        val magnitude = kotlin.math.abs(value)
        var digits = ""
        var exponent = 0
        for (precision in 1..MAXIMUM_SIGNIFICANT_DIGITS) {
            val scientific = String.format(Locale.ROOT, "%.${precision - 1}e", magnitude)
            if (scientific.toDouble() == magnitude || precision == MAXIMUM_SIGNIFICANT_DIGITS) {
                val mantissa = scientific.substringBefore('e')
                exponent = scientific.substringAfter('e').toInt()
                digits = mantissa.replace(".", "").trimEnd('0').ifEmpty { "0" }
                break
            }
        }
        val body = if (exponent < EXPONENT_LOWER || exponent >= EXPONENT_UPPER) {
            val mantissa = if (digits.length > 1) digits[0] + "." + digits.substring(1) else digits
            val sign = if (exponent < 0) "-" else "+"
            mantissa + "e" + sign + String.format(Locale.ROOT, "%02d", kotlin.math.abs(exponent))
        } else if (exponent >= digits.length - 1) {
            digits + "0".repeat(exponent - (digits.length - 1))
        } else if (exponent >= 0) {
            digits.substring(0, exponent + 1) + "." + digits.substring(exponent + 1)
        } else {
            "0." + "0".repeat(-exponent - 1) + digits
        }
        return if (negative) "-$body" else body
    }
}
