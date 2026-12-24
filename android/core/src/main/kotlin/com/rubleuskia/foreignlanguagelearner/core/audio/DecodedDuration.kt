package com.rubleuskia.foreignlanguagelearner.core.audio

/**
 * The length of an audio file is what this device's decoder says it is. For the same bytes `MediaMetadataRetriever`
 * rounds to the millisecond and AVFoundation counts samples (up to half a millisecond apart in either direction), and
 * for an MP3 without a Xing header they also disagree about the encoder's padding, by an MPEG frame (26 ms at 44.1 kHz,
 * 72 ms at 8 kHz). A time that was measured elsewhere, a listening position, a word or a phrase boundary, may
 * therefore lie a little past the end of the same file here.
 */
object DecodedDuration {
    /** One frame at any sample rate, and the allowance the book import gives subtitle cues; too short to hear. */
    const val TOLERANCE_SECONDS = 0.1

    /** [time] kept inside the file, or null when it lies too far past the end to be about the same file. */
    fun clamped(time: Double, duration: Double, tolerance: Double = TOLERANCE_SECONDS): Double? =
        if (time < duration + tolerance) minOf(time, duration) else null
}
