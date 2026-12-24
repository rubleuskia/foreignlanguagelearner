package com.rubleuskia.foreignlanguagelearner.core.util

/**
 * A message for the user from code that has no resources: [key] is the English text and the key of
 * `Localizable.strings`, its `%@` placeholders take [arguments] in order. The screen shows it in the interface
 * language; [toString] is the English text for logs and exceptions.
 */
data class LocalizableMessage(val key: String, val arguments: List<String>) {
    constructor(key: String, vararg arguments: String) : this(key, arguments.toList())

    override fun toString(): String {
        val values = arguments.iterator()
        return PLACEHOLDER.replace(key) { if (values.hasNext()) values.next() else it.value }
    }

    private companion object {
        val PLACEHOLDER = Regex("%@")
    }
}
