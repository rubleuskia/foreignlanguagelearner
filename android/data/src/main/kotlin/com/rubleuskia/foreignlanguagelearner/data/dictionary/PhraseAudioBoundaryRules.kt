package com.rubleuskia.foreignlanguagelearner.data.dictionary

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * The arithmetic of `PhraseAudioBoundaryEditor` in `PhraseAudioEditing.swift`: a slider window of ±5 s around the
 * phrase, boundaries on a 0.1 s grid that keep at least 0.1 s between them and stay inside the track, and the
 * numeric shift of one boundary by a positive number of seconds.
 */
object PhraseAudioBoundaryRules {
    const val WINDOW_SECONDS = 5.0
    const val STEP_SECONDS = 0.1
    private const val GRID = 10.0

    data class Bounds(val start: Double, val end: Double) {
        val range: ClosedFloatingPointRange<Double> get() = start..end
    }

    /** "Zoom to phrase": the slider shows five seconds on each side, clipped to the track. */
    fun window(bounds: Bounds, trackDuration: Double): ClosedFloatingPointRange<Double> =
        maxOf(0.0, bounds.start - WINDOW_SECONDS)..minOf(trackDuration, bounds.end + WINDOW_SECONDS)

    /** A positive, finite number of seconds; a decimal comma is accepted. */
    fun amount(text: String): Double? {
        val value = text.replace(',', '.').toDoubleOrNull() ?: return null
        return if (value.isFinite() && value > 0) value else null
    }

    /** A slider or accessibility change of one boundary, rounded to the grid and kept 0.1 s from the other. */
    fun changedBoundary(bounds: Bounds, value: Double, isEnd: Boolean, trackDuration: Double): Bounds {
        val rounded = (value * GRID).roundToLong() / GRID
        return if (isEnd) {
            bounds.copy(end = maxOf(minOf(trackDuration, rounded), ceil((bounds.start + STEP_SECONDS) * GRID) / GRID))
        } else {
            bounds.copy(start = minOf(maxOf(0.0, rounded), floor((bounds.end - STEP_SECONDS) * GRID) / GRID))
        }
    }

    /** "Apply shift": moves the start or the end earlier or later by [amount] seconds. */
    fun shifted(bounds: Bounds, amount: Double, later: Boolean, editingEnd: Boolean): Bounds {
        val delta = if (later) amount else -amount
        return Bounds(
            start = bounds.start + (if (editingEnd) 0.0 else delta),
            end = bounds.end + (if (editingEnd) delta else 0.0),
        )
    }

    /** The resolver's own checks on a range: finite, inside the track, start before end. */
    fun isValid(bounds: Bounds, trackDuration: Double): Boolean =
        bounds.start.isFinite() && bounds.end.isFinite() && bounds.start >= 0 && bounds.end > bounds.start &&
            bounds.end <= trackDuration && trackDuration.isFinite() && trackDuration > 0
}
