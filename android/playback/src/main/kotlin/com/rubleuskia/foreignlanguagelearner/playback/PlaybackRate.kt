package com.rubleuskia.foreignlanguagelearner.playback

import java.util.Locale

/** The playback speeds of the reader player; mirrors `PlaybackRate` in PlaybackController.swift. */
enum class PlaybackRate(val value: Float) {
    HALF(0.5f),
    THREE_QUARTERS(0.75f),
    NORMAL(1f),
    ONE_AND_HALF(1.5f),
    DOUBLE(2f),
    ;

    /** `0.5×`, `0.75×`, `1×`, `1.5×`, `2×`: the iOS title with up to two fraction digits and no trailing zeros. */
    val title: String
        get() {
            val number = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
            return "$number×"
        }
}
