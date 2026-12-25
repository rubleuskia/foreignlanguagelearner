package com.rubleuskia.foreignlanguagelearner.ui.common

import android.annotation.SuppressLint
import android.content.Context
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Looks up the resource for an English message that a service produced at runtime (an error, a status line),
 * the way `AppLanguage.text` does on iOS. The mapping is `tools/android-strings/keys.json`, bundled as an asset.
 * An unknown message is returned as it is.
 */
object Localize {
    @Volatile
    private var keys: Map<String, String>? = null

    fun text(context: Context, key: String): String {
        val name = names(context)[key] ?: return key
        val id = identifier(context, name)
        return if (id == 0) key else context.getString(id)
    }

    fun format(context: Context, key: String, vararg arguments: Any): String {
        val name = names(context)[key] ?: return key.format(*arguments)
        val id = identifier(context, name)
        return if (id == 0) key.format(*arguments) else context.getString(id, *arguments)
    }

    /** A message whose English form is the iOS key with `%@` and `%d` placeholders; a key without a resource stays English. */
    @Suppress("SpreadOperator") // `getString` takes its arguments only as varargs
    fun message(context: Context, message: LocalizableMessage): String {
        val id = names(context)[message.key]?.let { identifier(context, it) } ?: 0
        if (id == 0) return message.toString()
        val arguments = message.arguments + listOfNotNull(message.reason?.let { message(context, it) })
        return context.getString(id, *arguments.toTypedArray())
    }

    @SuppressLint("DiscouragedApi")
    private fun identifier(context: Context, name: String): Int =
        context.resources.getIdentifier(name, "string", context.packageName)

    private fun names(context: Context): Map<String, String> = keys ?: synchronized(this) {
        keys ?: load(context).also { keys = it }
    }

    private fun load(context: Context): Map<String, String> = runCatching {
        val text = context.assets.open(ASSET).use { it.readBytes().decodeToString() }
        Json.parseToJsonElement(text).jsonObject.mapValues { it.value.jsonPrimitive.content }
    }.getOrDefault(emptyMap())

    private const val ASSET = "string-keys.json"
}
