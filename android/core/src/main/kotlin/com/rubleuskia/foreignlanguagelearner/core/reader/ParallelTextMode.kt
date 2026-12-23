package com.rubleuskia.foreignlanguagelearner.core.reader

/**
 * The "Parallel text" section of the reader's "Aa" menu (`docs/PARALLEL_TEXT.md` §1), remembered per book under
 * `reader.parallel-text.<item UUID>`. Every mode but [OFF] translates the visible page's sentences automatically;
 * [UNDER] and [COLUMNS] also draw the translations on the page.
 */
enum class ParallelTextMode(val rawValue: String) {
    OFF("off"),
    TAP("tap"),
    UNDER("under"),
    COLUMNS("columns"),
    ;

    /** Whether the coordinator translates the visible page. */
    val translates: Boolean get() = this != OFF

    /** Whether translations are drawn on the page itself. */
    val drawsOnPage: Boolean get() = this == UNDER || this == COLUMNS

    companion object {
        fun from(rawValue: String?): ParallelTextMode = entries.firstOrNull { it.rawValue == rawValue } ?: OFF
    }
}
