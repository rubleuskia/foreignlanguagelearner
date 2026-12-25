package com.rubleuskia.foreignlanguagelearner.core.book

import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.Sha256
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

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
        private const val GIB = 1_024L * 1_024L * 1_024L
        private const val MIB = 1_024L * 1_024L

        val standard = BookImportLimits(
            maximumArchiveBytes = 4 * GIB,
            maximumExtractedBytes = 8 * GIB,
            maximumAudioBytes = 2 * GIB,
            maximumTracks = 100,
            maximumEntries = 1_000,
            maximumManifestBytes = MIB.toInt(),
            maximumTranscriptBytes = 10_000_000,
            maximumSubtitleBytes = 10_000_000,
            maximumCombinedSubtitleBytes = 50_000_000,
            reservedCapacityBytes = 256 * MIB,
        )
    }
}

/** `manifest.json` of a book package, schema v1 (`docs/book.schema.json`). */
@Serializable
data class BookManifest(
    val format: String,
    val schemaVersion: Int,
    val title: String,
    val sourceLanguage: String,
    val transcript: String,
    val tracks: List<Track>,
    val textMapping: TextMapping? = null,
) {
    @Serializable
    data class Track(
        val id: String,
        val title: String,
        val audio: String,
        val alignmentStatus: TrackAlignmentStatus,
        val subtitle: String? = null,
        val textRange: TextRange? = null,
        val wordTimings: String? = null,
    )

    @Serializable
    data class TextMapping(
        val normalization: String,
        val normalizedSHA256: String,
        val wordCount: Int,
    )

    @Serializable
    data class TextRange(
        val startWord: Int,
        val endWord: Int,
    )

    companion object {
        const val FORMAT_IDENTIFIER = "foreign-language-learner.book"
        const val SCHEMA_VERSION = 1
        const val FILE_NAME = "manifest.json"
    }
}

/** Optional root-level package resources, retained verbatim alongside manifest-referenced media. */
enum class BookPackageSupplement(val rawValue: String, val maximumBytes: Long) {
    PROVENANCE("provenance.json", 2_000_000),
    SOURCE_EPUB("source.epub", 10_000_000),
}

class BookManifestException(override val text: LocalizableMessage, cause: Throwable? = null) :
    Exception(text.toString(), cause),
    LocalizableFailure {
    constructor(key: String, cause: Throwable? = null) : this(LocalizableMessage(key), cause)
}

object BookTextNormalization {
    const val VERSION = "aligner-nfc-whitespace-v1"

    /** Unicode `White_Space` plus the ASCII separators U+001C–U+001F, exactly as the aligner splits words. */
    fun isWhitespace(char: Char): Boolean = SwiftText.isWhitespace(char) || char in '\u001C'..'\u001F'

    fun normalize(input: String): String {
        val nfc = SwiftText.nfc(input.replace("\uFEFF", ""))
        val words = nfc.split { isWhitespace(it) }.filter { it.isNotEmpty() }
        if (words.isEmpty()) throw BookManifestException("Transcript is empty after normalization.")
        return words.joinToString(" ")
    }

    fun words(input: String): List<String> = normalize(input).split(" ")

    fun sha256(normalized: String): String = Sha256.hex(normalized)

    private fun String.split(isSeparator: (Char) -> Boolean): List<String> {
        val result = mutableListOf<String>()
        var start = 0
        for (index in indices) {
            if (isSeparator(this[index])) {
                result.add(substring(start, index))
                start = index + 1
            }
        }
        result.add(substring(start))
        return result
    }
}

object BookManifestValidator {
    private val identifier = Regex("[A-Za-z0-9_-]{1,64}")
    private val language = Regex("[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*")
    private val sha256 = Regex("[0-9a-f]{64}")
    private val jsonPath = Regex("""at path:? \$\.?(\S*)""")
    private val jsonField = Regex("""[Ff]ields? (?:'(\w+)'|\[([^]]+)]) (?:is|are) required|unknown key '(\w+)'""")
    private val windowsDrive = Regex("^[A-Za-z]:.*")
    const val MAXIMUM_TITLE_SCALARS = 500
    const val MAXIMUM_LANGUAGE_BYTES = 64
    val AUDIO_EXTENSIONS: Set<String> = setOf("mp3", "m4a", "wav")
    val SUBTITLE_EXTENSIONS: Set<String> = setOf("srt", "vtt")

    /** The `sourceLanguage` grammar of the manifest: ASCII alphanumeric subtags joined by hyphens. */
    fun isLanguageTag(value: String): Boolean = language.matches(value)

    fun decode(data: ByteArray, transcriptData: ByteArray? = null, limits: BookImportLimits = BookImportLimits.standard): BookManifest {
        if (data.size > limits.maximumManifestBytes) throw BookManifestException("Manifest exceeds 1 MiB.")
        val manifest = try {
            SwiftJson.decode(BookManifest.serializer(), data, strict = true)
        } catch (error: SerializationException) {
            throw BookManifestException(
                LocalizableMessage("Manifest JSON does not match schema v1: %@", place(error)),
                error,
            )
        } catch (error: IllegalArgumentException) {
            throw BookManifestException(
                LocalizableMessage("Manifest JSON does not match schema v1: %@", place(error)),
                error,
            )
        }
        validate(manifest, transcriptData, limits)
        return manifest
    }

    /** The path of the field that did not decode, "tracks[0].title": the library describes the error in English. */
    private fun place(error: Exception): String {
        val description = error.message.orEmpty()
        val path = jsonPath.find(description)?.groupValues?.get(1)
        val field = jsonField.find(description)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
        val place = listOfNotNull(path?.takeIf { it.isNotEmpty() }, field).joinToString(".")
        return place.ifEmpty { BookManifest.FILE_NAME }
    }

    fun validate(manifest: BookManifest, transcriptData: ByteArray? = null, limits: BookImportLimits = BookImportLimits.standard) {
        if (manifest.format != BookManifest.FORMAT_IDENTIFIER) throw BookManifestException("Unknown book format.")
        if (manifest.schemaVersion != BookManifest.SCHEMA_VERSION) {
            throw BookManifestException(
                LocalizableMessage("Unsupported book schema version %@.", manifest.schemaVersion.toString()),
            )
        }
        val title = SwiftText.trimWhitespaceAndNewlines(manifest.title)
        if (title.isEmpty() || SwiftText.scalarCount(title) > MAXIMUM_TITLE_SCALARS) {
            throw BookManifestException("Book title must contain 1–500 Unicode scalars.")
        }
        val languageBytes = manifest.sourceLanguage.toByteArray(Charsets.UTF_8).size
        if (languageBytes > MAXIMUM_LANGUAGE_BYTES || !language.matches(manifest.sourceLanguage)) {
            throw BookManifestException("sourceLanguage must be a nonempty ASCII language tag.")
        }
        validatePath(manifest.transcript, setOf("txt"))
        if (manifest.tracks.size !in 1..limits.maximumTracks) {
            throw BookManifestException(
                "A book must contain 1–100 tracks.",
            )
        }
        val ids = HashSet<String>()
        val audioPaths = HashSet<String>()
        for (track in manifest.tracks) {
            if (!identifier.matches(track.id) || !ids.add(track.id)) {
                throw BookManifestException("Track IDs must be unique ASCII identifiers.")
            }
            val trackTitle = SwiftText.trimWhitespaceAndNewlines(track.title)
            if (trackTitle.isEmpty() || SwiftText.scalarCount(trackTitle) > MAXIMUM_TITLE_SCALARS) {
                throw BookManifestException(LocalizableMessage("Track %@ has an invalid title.", track.id))
            }
            validatePath(track.audio, AUDIO_EXTENSIONS)
            if (!audioPaths.add(
                    normalizedCollisionKey(track.audio),
                )
            ) {
                throw BookManifestException("Audio paths must be unique.")
            }
            when (track.alignmentStatus) {
                TrackAlignmentStatus.UNTIMED -> if (track.subtitle != null || track.wordTimings != null) {
                    throw BookManifestException(
                        LocalizableMessage("Untimed track %@ must not reference subtitles.", track.id),
                    )
                }
                TrackAlignmentStatus.ALIGNED, TrackAlignmentStatus.REVIEW_REQUIRED -> {
                    val subtitle = track.subtitle ?: throw BookManifestException(
                        LocalizableMessage("Timed track %@ requires subtitles.", track.id),
                    )
                    validatePath(subtitle, SUBTITLE_EXTENSIONS)
                    track.wordTimings?.let { validatePath(it, setOf("json")) }
                }
            }
        }
        validateMapping(manifest, transcriptData)
    }

    fun validatePath(path: String, extensions: Set<String>? = null) {
        if (path.isEmpty() || path.startsWith("/") || path.contains("\\") || path.contains("\u0000")) {
            throw BookManifestException(LocalizableMessage("Unsafe archive path: %@", path))
        }
        if (path.any {
                it < '\u0020' || it == '\u007F'
            }
        ) {
            throw BookManifestException("Archive paths cannot contain control characters.")
        }
        val components = path.split("/")
        if (components.any {
                it.isEmpty() || it == "." || it == ".."
            }
        ) {
            throw BookManifestException(LocalizableMessage("Unsafe archive path: %@", path))
        }
        if (windowsDrive.matches(
                components.first(),
            )
        ) {
            throw BookManifestException("Windows drive paths are not allowed.")
        }
        if (extensions != null && !extensions.contains(SwiftText.pathExtension(path).lowercase())) {
            throw BookManifestException(LocalizableMessage("Unsupported file type: %@", path))
        }
    }

    /** NFC then full case folding: `A/CAFÉ.MP3` and `a/cafe\u0301.mp3` collide. */
    fun normalizedCollisionKey(path: String): String = SwiftText.caseFold(SwiftText.nfc(path))

    private fun validateMapping(manifest: BookManifest, transcriptData: ByteArray?) {
        val ranges = manifest.tracks.mapNotNull { it.textRange }
        if ((manifest.textMapping == null) != ranges.isEmpty() || (ranges.isNotEmpty() && ranges.size != manifest.tracks.size)) {
            throw BookManifestException("textMapping and every track textRange must appear together.")
        }
        val mapping = manifest.textMapping ?: return
        if (mapping.normalization != BookTextNormalization.VERSION || !sha256.matches(mapping.normalizedSHA256) || mapping.wordCount <= 0) {
            throw BookManifestException("Invalid textMapping.")
        }
        var expectedStart = 0
        for (range in ranges) {
            if (range.startWord != expectedStart || range.endWord <= range.startWord || range.endWord > mapping.wordCount) {
                throw BookManifestException("Track text ranges must be contiguous half-open ranges.")
            }
            expectedStart = range.endWord
        }
        if (expectedStart != mapping.wordCount) {
            throw BookManifestException(
                "Track text ranges must cover the full transcript.",
            )
        }
        if (transcriptData != null) {
            val text = decodeUtf8(transcriptData)
            if (transcriptData.size > BookImportLimits.standard.maximumTranscriptBytes || text == null) {
                throw BookManifestException("Transcript must be nonempty UTF-8 under 10 MB.")
            }
            val normalized = BookTextNormalization.normalize(text)
            if (normalized.split(" ").size != mapping.wordCount || BookTextNormalization.sha256(normalized) != mapping.normalizedSHA256) {
                throw BookManifestException("Transcript does not match textMapping hash and word count.")
            }
        }
    }

    /** `String(data:encoding:.utf8)`: `null` for malformed UTF-8 instead of replacement characters. */
    fun decodeUtf8(data: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
}
