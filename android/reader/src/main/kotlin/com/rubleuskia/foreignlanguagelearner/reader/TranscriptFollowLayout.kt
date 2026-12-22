package com.rubleuskia.foreignlanguagelearner.reader

/**
 * Where the vertical transcript scrolls to keep the active cue in the reading zone: the cue's first
 * line stays between 35 % and 60 % of the viewport, and when it leaves that band it is brought to 40 %.
 * All values are pixels in the scroll content's coordinates; `topInset` and `bottomInset` are the
 * parts of the viewport covered by bars.
 */
object TranscriptFollowLayout {
    private const val DEFAULT_ANCHOR = 0.5f
    private const val FOLLOW_ANCHOR = 0.40f
    private const val ZONE_TOP = 0.35f
    private const val ZONE_BOTTOM = 0.60f

    /** The scroll offset that puts the middle of `lineTop..lineBottom` at `anchor` of the visible height, clamped. */
    fun targetOffsetY(
        lineTop: Float,
        lineBottom: Float,
        viewportHeight: Float,
        contentHeight: Float,
        topInset: Float = 0f,
        bottomInset: Float = 0f,
        anchor: Float = DEFAULT_ANCHOR,
    ): Float? {
        val visibleHeight = viewportHeight - topInset - bottomInset
        val middle = (lineTop + lineBottom) / 2
        if (visibleHeight <= 0 || !middle.isFinite() || !contentHeight.isFinite()) return null
        val minimum = 0f
        val maximum = maxOf(minimum, contentHeight - viewportHeight + bottomInset)
        val target = middle - topInset - visibleHeight * anchor
        return target.coerceIn(minimum, maximum)
    }

    /** `null` when the line is already in the 35–60 % zone and the move is not forced. */
    fun followOffsetY(
        lineTop: Float,
        lineBottom: Float,
        currentOffset: Float,
        viewportHeight: Float,
        contentHeight: Float,
        topInset: Float = 0f,
        bottomInset: Float = 0f,
        force: Boolean,
    ): Float? {
        val visibleHeight = viewportHeight - topInset - bottomInset
        if (visibleHeight <= 0) return null
        val relativeY = (lineTop + lineBottom) / 2 - currentOffset - topInset
        if (!force && relativeY >= visibleHeight * ZONE_TOP && relativeY <= visibleHeight * ZONE_BOTTOM) return null
        return targetOffsetY(lineTop, lineBottom, viewportHeight, contentHeight, topInset, bottomInset, FOLLOW_ANCHOR)
    }
}
