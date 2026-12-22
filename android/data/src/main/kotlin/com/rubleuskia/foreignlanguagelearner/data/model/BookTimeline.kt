package com.rubleuskia.foreignlanguagelearner.data.model

// TODO(phase1): replace with the core BookTimeline once the shared algorithms land there.

class BookTimelineException(message: String) : Exception(message)

/** Global playback time across the ordered tracks of a book (`App/Services/BookTimeline.swift`). */
class BookTimeline private constructor(
    val trackIDs: List<String>,
    val durations: List<Double>,
    val offsets: List<Double>,
    val total: Double,
) {
    data class Location(val index: Int, val trackID: String, val localTime: Double)

    @Throws(BookTimelineException::class)
    fun location(seconds: Double): Location {
        if (!seconds.isFinite()) throw BookTimelineException("Playback time must be finite.")
        val clamped = seconds.coerceIn(0.0, total)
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
        val index = (low - 1).coerceAtLeast(0)
        return Location(index, trackIDs[index], clamped - offsets[index])
    }

    @Throws(BookTimelineException::class)
    fun globalTime(trackID: String, localTime: Double): Double {
        if (!localTime.isFinite()) throw BookTimelineException("Playback time must be finite.")
        val index = trackIDs.indexOf(trackID)
        if (index < 0) throw BookTimelineException("Track $trackID has an invalid duration.")
        return offsets[index] + localTime.coerceIn(0.0, durations[index])
    }

    companion object {
        @Throws(BookTimelineException::class)
        fun of(tracks: List<LearningTrack>): BookTimeline {
            if (tracks.isEmpty()) throw BookTimelineException("A book must contain at least one track.")
            val offsets = ArrayList<Double>(tracks.size)
            var total = 0.0
            for (track in tracks) {
                if (!track.duration.isFinite() || track.duration <= 0) {
                    throw BookTimelineException("Track ${track.id} has an invalid duration.")
                }
                offsets += total
                total += track.duration
                if (!total.isFinite()) throw BookTimelineException("The combined book duration is invalid.")
            }
            return BookTimeline(tracks.map { it.id }, tracks.map { it.duration }, offsets, total)
        }
    }
}
