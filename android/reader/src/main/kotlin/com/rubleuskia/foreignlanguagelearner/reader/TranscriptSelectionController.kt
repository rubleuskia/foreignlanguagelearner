package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextLayoutResult
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range

/**
 * The selection of one chapter across its pages (`BookSelectionController` on iOS). Selecting is
 * separate from acting: a tap selects a word, taps on neighbouring words or the handles shape a
 * phrase, and the reader's dock offers the actions. The controller owns the rules and the reported
 * range; the gesture layer feeds it words and offsets resolved from the laid-out text. A screen that is built
 * again (a rotation) hands back the selection its dock still shows as [initialSelection].
 */
@Stable
class TranscriptSelectionController(text: String, language: String, initialSelection: Utf16Range? = null) {
    var text: String = text
    var language: String = language
    var onSelectionChange: (Utf16Range?) -> Unit = {}
    var onSelectionBegan: () -> Unit = {}

    /** Called when the reader starts selecting: following the audio stops, as on a manual page turn. */
    var onManualStart: () -> Unit = {}

    private var selection: CrossPageSelection? = initialSelection?.let(::CrossPageSelection)
    private var reported: Utf16Range? = initialSelection

    /** The selected range in chapter offsets, or `null`. */
    var range: Utf16Range? by mutableStateOf(initialSelection)
        private set

    var isDragging: Boolean by mutableStateOf(false)
        private set

    /** The word under a tap, or `null` for margins, blank lines and punctuation. */
    fun wordAt(offset: Int?): Utf16Range? {
        val word = CrossPageSelection.word(offset ?: return null, text, language)
        return if (CrossPageSelection.isWord(word, text)) word else null
    }

    fun tap(word: Utf16Range?) {
        if (word == null) {
            clear()
            return
        }
        val next = CrossPageSelection.tapped(selection?.range, word, text)
        if (next != null) select(next) else clear()
    }

    fun longPress(word: Utf16Range?) {
        select(word ?: return)
    }

    fun beginDrag(endpoint: CrossPageSelection.Endpoint) {
        val current = selection ?: return
        isDragging = true
        current.beginDragging(endpoint)
    }

    /** Moves the dragged end to the word edge nearest `offset` (chapter offsets). */
    fun drag(offset: Int) {
        val current = selection ?: return
        current.extend(offset, text, language)
        range = current.range
    }

    fun endDrag() {
        if (!isDragging) return
        isDragging = false
        report()
    }

    fun clear(report: Boolean = true) {
        if (selection == null && !isDragging) return
        selection = null
        isDragging = false
        range = null
        if (report) report()
    }

    /**
     * TalkBack: moves an end by one word. Returns the chapter offset the moved end now sits at, so
     * the pager can turn to the page that holds it.
     */
    fun adjust(endpoint: CrossPageSelection.Endpoint, delta: Int): Int? {
        val current = selection ?: return null
        current.beginDragging(endpoint)
        val value = if (endpoint == CrossPageSelection.Endpoint.START) current.range.location else current.range.end
        var probe = if (delta > 0) value else value - 1
        while (probe in text.indices && SwiftText.isWhitespaceOrNewline(text[probe])) probe += delta
        val word = CrossPageSelection.word(probe, text, language)
        current.extend(if (delta > 0) word.end else word.location, text, language)
        range = current.range
        report()
        return if (endpoint == CrossPageSelection.Endpoint.START) current.range.location else current.range.end - 1
    }

    /** At most 160 units of the selected text, for the handles' accessibility value. */
    fun excerpt(): String {
        val current = range ?: return ""
        val limited = BookTextPagination.composedSequences(
            text,
            Utf16Range(current.location, minOf(EXCERPT_LENGTH, current.length)),
        )
        return limited.substring(text)
    }

    private fun select(next: Utf16Range) {
        val began = selection == null
        selection = CrossPageSelection(next)
        range = next
        if (began) {
            onSelectionBegan()
            onManualStart()
        }
        report()
    }

    private fun report() {
        val current = range
        if (current == reported) return
        reported = current
        onSelectionChange(current)
    }

    private companion object {
        const val EXCERPT_LENGTH = 160
    }
}

/** Where a laid-out block of the chapter is: the chapter offset of its first character, its text layout and its coordinates. */
class BlockGeometry(val base: Int, val layout: TextLayoutResult, val coordinates: LayoutCoordinates) {
    val length: Int get() = layout.layoutInput.text.length
}

/** The laid-out blocks of one page, in reading order: one for a plain page, one per sentence in the parallel text modes. */
class PageGeometry(val blocks: List<BlockGeometry>) {
    /** The first block's layout: the vertical transcript and plain pages have exactly one. */
    val layout: TextLayoutResult get() = blocks.first().layout
    val coordinates: LayoutCoordinates get() = blocks.first().coordinates

    /** The block holding the chapter offset [value]; offsets outside the page clamp to the first or last block. */
    fun blockFor(value: Int): BlockGeometry = blocks.lastOrNull { value >= it.base } ?: blocks.first()
}

/** The laid-out blocks a transcript currently shows, by page index (the vertical transcript uses index 0). */
@Stable
class TranscriptGeometryRegistry {
    private data class Key(val page: Int, val block: Int)

    val pages = mutableStateMapOf<Int, PageGeometry>()
    private val bases = HashMap<Key, Int>()
    private val layouts = HashMap<Key, TextLayoutResult>()
    private val coordinates = HashMap<Key, LayoutCoordinates>()
    private val places = HashMap<Key, Offset>()

    /** Changes whenever a text block moved on the screen, by a scroll as well: what is drawn over a word follows it. */
    var moves: Int by mutableIntStateOf(0)
        private set

    fun layout(index: Int, layout: TextLayoutResult, block: Int = 0, base: Int = 0) {
        val key = Key(index, block)
        bases[key] = base
        layouts[key] = layout
        publish(index)
    }

    fun positioned(index: Int, coordinates: LayoutCoordinates, block: Int = 0) {
        val key = Key(index, block)
        val known = this.coordinates[key]
        this.coordinates[key] = coordinates
        if (known !== coordinates) publish(index)
        val place = coordinates.positionInRoot()
        if (places.put(key, place) != place) moves += 1
    }

    fun remove(index: Int, block: Int = 0) {
        val key = Key(index, block)
        bases.remove(key)
        layouts.remove(key)
        coordinates.remove(key)
        places.remove(key)
        publish(index)
    }

    private fun publish(index: Int) {
        val blocks = layouts.keys.filter { it.page == index }.sortedBy { it.block }.mapNotNull { key ->
            val layout = layouts[key] ?: return@mapNotNull null
            val coordinates = coordinates[key] ?: return@mapNotNull null
            BlockGeometry(bases[key] ?: 0, layout, coordinates)
        }
        if (blocks.isEmpty()) pages.remove(index) else pages[index] = PageGeometry(blocks)
    }
}

/** Glyph hit-testing on a `TextLayoutResult`, in the text's own coordinates. */
object ReaderTextHit {
    /** A few dp of slack for a fingertip, far less than a paragraph gap. */
    const val SLACK_DP = 6f

    /**
     * Character offset of the glyph under `point`, or `null` in a margin, after a line end or between
     * paragraphs. `getOffsetForPosition` answers with the nearest cursor position, so the glyphs on
     * both sides of it are tested: the one under the point first, then either within the slack.
     */
    fun offset(point: Offset, layout: TextLayoutResult, slackPx: Float): Int? {
        val length = layout.layoutInput.text.length
        if (length == 0 || point.y < -slackPx || point.y > layout.size.height + slackPx) return null
        val cursor = layout.getOffsetForPosition(point)
        val line = layout.getLineForVerticalPosition(point.y)
        val candidates = listOf(
            cursor,
            cursor - 1,
        ).filter { it in 0 until length && layout.getLineForOffset(it) == line }
        return candidates.firstOrNull { contains(layout.getBoundingBox(it), point, 0f) }
            ?: candidates.firstOrNull { contains(layout.getBoundingBox(it), point, slackPx) }
    }

    private fun contains(box: Rect, point: Offset, slack: Float): Boolean =
        point.x >= box.left - slack && point.x <= box.right + slack && point.y >= box.top - slack && point.y <= box.bottom + slack

    /** `closestPosition(to:)`: the offset nearest `point`, for handle drags. */
    fun closest(point: Offset, layout: TextLayoutResult): Int = layout.getOffsetForPosition(point)
}
