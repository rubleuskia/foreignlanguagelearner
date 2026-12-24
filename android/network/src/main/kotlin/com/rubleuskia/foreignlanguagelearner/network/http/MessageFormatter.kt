package com.rubleuskia.foreignlanguagelearner.network.http

import java.util.Locale

/**
 * `AppLanguage.format` on iOS: a user message with values substituted, in the interface language. The services
 * format at the moment they fail, as the iOS services do, because a message with a value in it is no longer a key
 * the UI could look up. The app binds the localizing formatter; [ENGLISH] formats the key itself.
 */
fun interface MessageFormatter {
    fun format(key: String, vararg arguments: Any): String

    companion object {
        @Suppress("SpreadOperator") // One or two values per message; the copy is negligible.
        val ENGLISH = MessageFormatter { key, arguments -> String.format(Locale.ROOT, key, *arguments) }
    }
}
