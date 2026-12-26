package com.rubleuskia.foreignlanguagelearner.data.dictionary

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * The arithmetic of `PhraseAudioBoundaryEditor` in `PhraseAudioEditing.swift`: boundaries on a 0.1 s grid that keep
 * at least 0.1 s between them and stay inside the limit the resolver gives (`PhraseAudioSourceResolver.manualWindow`),
 * and the numeric shift of one boundary by a positive number of seconds.
 */
object PhraseAudioBoundaryRules {
    const val STEP_SECONDS = 0.1
    private const val LIMIT_TOLERANCE = 0.0001
    private const val GRID = 10.0

    data class Bounds(val start: Double, val end: Double) {
        val range: ClosedFloatingPointRange<Double> get() = start..end
    }

    /** A positive, finite number of seconds; a decimal comma is accepted. */
    fun amount(text: String): Double? {
        val value = text.replace(',', '.').toDoubleOrNull() ?: return null
        return if (value.isFinite() && value > 0) value else null
    }

    /** A slider or accessibility change of one boundary, rounded to the grid and kept 0.1 s from the other. */
    fun changedBoundary(
        bounds: Bounds,
        value: Double,
        isEnd: Boolean,
        limit: ClosedFloatingPointRange<Double>,
    ): Bounds {
        val rounded = (value * GRID).roundToLong() / GRID
        val changed = if (isEnd) {
            bounds.copy(
                end = maxOf(minOf(limit.endInclusive, rounded), ceil((bounds.start + STEP_SECONDS) * GRID) / GRID),
            )
        } else {
            bounds.copy(start = minOf(maxOf(limit.start, rounded), floor((bounds.end - STEP_SECONDS) * GRID) / GRID))
        }
        return if (isValid(changed, limit)) changed else bounds
    }

    /** "Apply shift": moves the start or the end earlier or later by [amount] seconds. */
    fun shifted(bounds: Bounds, amount: Double, later: Boolean, editingEnd: Boolean): Bounds {
        val delta = if (later) amount else -amount
        return Bounds(
            start = bounds.start + (if (editingEnd) 0.0 else delta),
            end = bounds.end + (if (editingEnd) delta else 0.0),
        )
    }

    /** The resolver's own checks on a range: finite, start before end, inside the limit around the automatic clip. */
    fun isValid(bounds: Bounds, limit: ClosedFloatingPointRange<Double>): Boolean =
        bounds.start.isFinite() && bounds.end.isFinite() && bounds.end > bounds.start &&
            bounds.start >= limit.start - LIMIT_TOLERANCE && bounds.end <= limit.endInclusive + LIMIT_TOLERANCE
}
