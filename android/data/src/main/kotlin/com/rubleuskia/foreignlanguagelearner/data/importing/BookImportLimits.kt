package com.rubleuskia.foreignlanguagelearner.data.importing

/** Size and count limits of a book import; the same values as `BookImportLimits.standard` on iOS. */
data class BookImportLimits(
    val maximumArchiveBytes: Long,
    val maximumExtractedBytes: Long,
    val maximumAudioBytes: Long,
    val maximumTracks: Int,
    val maximumEntries: Int,
    val maximumManifestBytes: Int,
    val maximumTranscriptBytes: Int,
    val maximumSubtitleBytes: Int,
    val maximumCombinedSubtitleBytes: Int,
    val reservedCapacityBytes: Long,
) {
    companion object {
        private const val KIB = 1024L
        private const val MIB = KIB * KIB
        private const val GIB = MIB * KIB
        const val MAXIMUM_WORD_TIMINGS_BYTES = 10_000_000L
        const val MAXIMUM_COMBINED_WORD_TIMINGS_BYTES = 50_000_000L
        const val MAXIMUM_TITLE_SCALARS = 500
        const val MAXIMUM_LANGUAGE_BYTES = 64

        val standard = BookImportLimits(
            maximumArchiveBytes = 4 * GIB,
            maximumExtractedBytes = 8 * GIB,
            maximumAudioBytes = 2 * GIB,
            maximumTracks = 100,
            maximumEntries = 1_000,
            maximumManifestBytes = (1 * MIB).toInt(),
            maximumTranscriptBytes = 10_000_000,
            maximumSubtitleBytes = 10_000_000,
            maximumCombinedSubtitleBytes = 50_000_000,
            reservedCapacityBytes = 256 * MIB,
        )
    }
}
