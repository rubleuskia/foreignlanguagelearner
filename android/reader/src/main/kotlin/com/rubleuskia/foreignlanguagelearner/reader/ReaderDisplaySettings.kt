package com.rubleuskia.foreignlanguagelearner.reader

/** How the chapter is presented; the value is stored under the iOS key `reader.text-layout`. */
enum class ReaderTextLayout(val rawValue: String) {
    PAGES("pages"),
    VERTICAL("vertical"),
    ;

    companion object {
        fun from(rawValue: String?): ReaderTextLayout = entries.firstOrNull { it.rawValue == rawValue } ?: PAGES
    }
}

/** The text size steps of the "Aa" menu (`reader.font-scale` on iOS): 0.75–1.75 in steps of 0.125. */
object ReaderFontScale {
    const val MINIMUM = 0.75
    const val MAXIMUM = 1.75
    const val DEFAULT = 1.0
    const val STEP = 0.125

    fun smaller(scale: Double): Double = maxOf(MINIMUM, scale - STEP)

    fun larger(scale: Double): Double = minOf(MAXIMUM, scale + STEP)

    fun clamped(scale: Double): Double = scale.coerceIn(MINIMUM, MAXIMUM)
}

/** The rows of the chapter picker, captured when it opens so playback ticks do not rebuild an open sheet. */
data class ChapterPickerSnapshot(val chapters: List<Chapter>, val selectedID: String?) {
    data class Chapter(val id: String, val title: String, val completed: Boolean, val durationSeconds: Double)

    companion object {
        private const val SECONDS_PER_HOUR = 3_600
        private const val SECONDS_PER_MINUTE = 60

        /** `H:MM:SS` or `M:SS`; an en dash for an unknown duration. */
        fun formattedDuration(duration: Double): String {
            if (!duration.isFinite() || duration < 0 || duration >= Int.MAX_VALUE.toDouble()) return "–"
            val seconds = Math.round(duration).toInt()
            val hours = seconds / SECONDS_PER_HOUR
            val minutes = (seconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
            val remainder = seconds % SECONDS_PER_MINUTE
            return if (hours > 0) {
                String.format(java.util.Locale.ROOT, "%d:%02d:%02d", hours, minutes, remainder)
            } else {
                String.format(java.util.Locale.ROOT, "%d:%02d", minutes, remainder)
            }
        }
    }
}
