package com.rubleuskia.foreignlanguagelearner.core.util

/**
 * A message for the user from code that has no resources: [key] is the English text and the key of
 * `Localizable.strings`, its `%@` and `%d` placeholders take [arguments] in order. The screen shows it in the interface
 * language; [toString] is the English text for logs and exceptions.
 *
 * A [reason] is a message too: it takes the placeholder after the arguments and is translated on its own.
 */
data class LocalizableMessage(val key: String, val arguments: List<Any>, val reason: LocalizableMessage? = null) {
    constructor(key: String, vararg arguments: String) : this(key, arguments.toList())

    constructor(key: String, number: Int) : this(key, listOf(number))

    override fun toString(): String {
        val values = (arguments + listOfNotNull(reason)).iterator()
        return PLACEHOLDER.replace(key) { if (values.hasNext()) values.next().toString() else it.value }
    }

    private companion object {
        val PLACEHOLDER = Regex("%[@d]")
    }
}
