package com.rubleuskia.foreignlanguagelearner.data.model

import kotlin.math.abs

/** Splits a timed transcript into parts of about the target length at cue boundaries (`LearningPartPlanner` on iOS). */
object LearningPartPlanner {
    fun makeParts(segments: List<TranscriptSegment>, duration: Double, targetDuration: Double): List<LearningPart> {
        if (duration <= 0 || targetDuration <= 0 || segments.none { it.start != null && it.end != null }) return emptyList()
        val cueEnds = segments.mapNotNull { it.end }.filter { it > 0 && it < duration }.sorted()
        val parts = mutableListOf<LearningPart>()
        var start = 0.0
        while (duration - start > targetDuration) {
            val target = start + targetDuration
            val boundary = cueEnds.minByOrNull { abs(it - target) } ?: target
            if (boundary <= start) break
            parts += LearningPart(start = start, end = boundary)
            start = boundary
        }
        if (start < duration) parts += LearningPart(start = start, end = duration)
        return if (parts.size > 1) parts else emptyList()
    }
}
