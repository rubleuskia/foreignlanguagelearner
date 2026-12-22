package com.rubleuskia.foreignlanguagelearner.core.library

class BookTimelineException(val error: BookTimeline.TimelineError) : Exception(error.message)

/** The global playback scale of a multi-track book: half-open track intervals, exact total. */
class BookTimeline private constructor(
    val trackIDs: List<String>,
    val durations: List<Double>,
    val offsets: List<Double>,
    val total: Double,
) {
    data class Location(val index: Int, val trackID: String, val localTime: Double)

    sealed class TimelineError(val message: String) {
        data object NoTracks : TimelineError("A book must contain at least one track.")
        data class InvalidDuration(val trackID: String) : TimelineError("Track $trackID has an invalid duration.")
        data object InvalidTotal : TimelineError("The combined book duration is invalid.")
        data object InvalidTime : TimelineError("Playback time must be finite.")
    }

    fun location(seconds: Double): Location {
        if (!seconds.isFinite()) throw BookTimelineException(TimelineError.InvalidTime)
        val clamped = minOf(maxOf(0.0, seconds), total)
        if (clamped == total) {
            val index = trackIDs.size - 1
            return Location(index, trackIDs[index], durations[index])
        }
        var low = 0
        var high = offsets.size
        while (low < high) {
            val middle = (low + high) / 2
            if (offsets[middle] <= clamped) low = middle + 1 else high = middle
        }
        val index = maxOf(0, low - 1)
        return Location(index, trackIDs[index], clamped - offsets[index])
    }

    fun globalTime(trackID: String, localTime: Double): Double {
        if (!localTime.isFinite()) throw BookTimelineException(TimelineError.InvalidTime)
        val index = trackIDs.indexOf(trackID)
        if (index < 0) throw BookTimelineException(TimelineError.InvalidDuration(trackID))
        return offsets[index] + minOf(maxOf(0.0, localTime), durations[index])
    }

    companion object {
        fun of(tracks: List<Pair<String, Double>>): BookTimeline {
            if (tracks.isEmpty()) throw BookTimelineException(TimelineError.NoTracks)
            val offsets = mutableListOf<Double>()
            var total = 0.0
            for ((id, duration) in tracks) {
                if (!duration.isFinite() || duration <= 0) {
                    throw BookTimelineException(
                        TimelineError.InvalidDuration(id),
                    )
                }
                offsets.add(total)
                total += duration
                if (!total.isFinite()) throw BookTimelineException(TimelineError.InvalidTotal)
            }
            return BookTimeline(tracks.map { it.first }, tracks.map { it.second }, offsets, total)
        }

        fun ofTracks(tracks: List<LearningTrack>): BookTimeline = of(tracks.map { it.id to it.duration })
    }
}
