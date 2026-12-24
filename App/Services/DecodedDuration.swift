import Foundation

/// The length of an audio file is what this device's decoder says it is. For the same bytes AVFoundation counts samples
/// and Android's `MediaMetadataRetriever` rounds to the millisecond (up to half a millisecond apart in either
/// direction), and for an MP3 without a Xing header they also disagree about the encoder's padding, by an MPEG frame
/// (26 ms at 44.1 kHz, 72 ms at 8 kHz). A time that was measured elsewhere, a listening position, a word or a phrase
/// boundary, may therefore lie a little past the end of the same file here.
enum DecodedDuration {
    /// One frame at any sample rate, and the allowance the book import gives subtitle cues; too short to hear.
    static let tolerance = 0.1

    /// `time` kept inside the file, or nil when it lies too far past the end to be about the same file.
    static func clamped(_ time: Double, to duration: Double, tolerance: Double = tolerance) -> Double? {
        time < duration + tolerance ? min(time, duration) : nil
    }
}
