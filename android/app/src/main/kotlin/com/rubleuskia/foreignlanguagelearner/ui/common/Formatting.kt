package com.rubleuskia.foreignlanguagelearner.ui.common

import android.content.Context
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.os.ConfigurationCompat
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import java.util.Locale

/** The presentation helpers of `BookLibraryDesign` and `SourceLanguage.name` on iOS. */
object Formatting {
    private const val SECONDS_PER_MINUTE = 60
    private const val SECONDS_PER_HOUR = 3600

    /** `h:mm:ss` or `m:ss`; invalid values read as `0:00`. */
    fun time(value: Double): String {
        if (!value.isFinite() || value <= 0 || value >= Long.MAX_VALUE.toDouble()) return "0:00"
        val seconds = value.toLong()
        return if (seconds >= SECONDS_PER_HOUR) {
            "%d:%02d:%02d".format(
                Locale.ROOT,
                seconds / SECONDS_PER_HOUR,
                seconds / SECONDS_PER_MINUTE % SECONDS_PER_MINUTE,
                seconds % SECONDS_PER_MINUTE,
            )
        } else {
            "%d:%02d".format(Locale.ROOT, seconds / SECONDS_PER_MINUTE, seconds % SECONDS_PER_MINUTE)
        }
    }

    fun percent(value: Double): String {
        val clamped = if (value.isFinite()) value.coerceIn(0.0, 1.0) else 0.0
        return "${(clamped * PERCENT).toInt()}%"
    }

    fun bytes(context: Context, value: Long): String = Formatter.formatFileSize(context, value)

    /** A size as the plans name it ("3.4 GB" of "10 GB"): decimal units, as the server counts a gigabyte. */
    fun storage(context: Context, value: Long): String = Formatter.formatShortFileSize(context, value)

    /** The language name in the interface language, capitalized (`SourceLanguage.name(for:)`). */
    fun languageName(code: String, locale: Locale): String {
        val name = Locale(code).getDisplayLanguage(locale)
        if (name.isEmpty() || name == code) return code
        return name.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }

    private const val PERCENT = 100
}

@Composable
fun languageName(code: String): String {
    val configuration = LocalConfiguration.current
    val locale = ConfigurationCompat.getLocales(configuration)[0] ?: Locale.getDefault()
    return Formatting.languageName(code, locale)
}

@Composable
fun localizedMessage(key: String?): String? {
    val context = LocalContext.current
    return key?.let { Localize.text(context, it) }
}

@Composable
fun localizedMessage(message: LocalizableMessage?): String? {
    val context = LocalContext.current
    return message?.let { Localize.message(context, it) }
}
