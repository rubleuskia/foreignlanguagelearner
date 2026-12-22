package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.data.db.sha256Hex
import com.rubleuskia.foreignlanguagelearner.data.library.BookImportException
import com.rubleuskia.foreignlanguagelearner.data.library.BookPaths
import com.rubleuskia.foreignlanguagelearner.data.model.TrackAlignmentStatus
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.text.Normalizer

/**
 * `manifest.json` of a complete book ZIP, schema v1.
 * TODO(phase1): replace with the manifest model and validator from `core` once phase 1 lands.
 */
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
        val alignmentStatus: AlignmentStatus,
        val subtitle: String? = null,
        val textRange: TextRange? = null,
        val wordTimings: String? = null,
    )

    @Serializable
    enum class AlignmentStatus(val status: TrackAlignmentStatus) {
        @SerialName("aligned")
        ALIGNED(TrackAlignmentStatus.ALIGNED),

        @SerialName("review-required")
        REVIEW_REQUIRED(TrackAlignmentStatus.REVIEW_REQUIRED),

        @SerialName("untimed")
        UNTIMED(TrackAlignmentStatus.UNTIMED),
        ;

        companion object {
            fun of(status: TrackAlignmentStatus): AlignmentStatus = entries.first { it.status == status }
        }
    }

    @Serializable
    data class TextMapping(val normalization: String, val normalizedSHA256: String, val wordCount: Int)

    @Serializable
    data class TextRange(val startWord: Int, val endWord: Int)

    companion object {
        const val FORMAT_IDENTIFIER = "foreign-language-learner.book"
        const val SCHEMA_VERSION = 1
        const val FILE_NAME = "manifest.json"
    }
}

/** Optional root-level package resources kept verbatim next to the manifest-referenced media. */
enum class BookPackageSupplement(val fileName: String, val maximumBytes: Long) {
    PROVENANCE("provenance.json", 2_000_000),
    SOURCE_EPUB("source.epub", 10_000_000),
}

/** NFC + single spaces: the text identity a package's `textMapping` is computed over. TODO(phase1): from `core`. */
object BookTextNormalization {
    const val VERSION = "aligner-nfc-whitespace-v1"
    private val whitespace = Regex(
        "[\\u0009\\u000A\\u000B\\u000C\\u000D\\u001C\\u001D\\u001E\\u001F\\u0020\\u0085\\u00A0\\u1680\\u2000-\\u200A" +
            "\\u2028\\u2029\\u202F\\u205F\\u3000]+",
    )

    @Throws(BookImportException::class)
    fun normalize(input: String): String {
        val nfc = Normalizer.normalize(input.replace("\uFEFF", ""), Normalizer.Form.NFC)
        val words = nfc.split(whitespace).filter { it.isNotEmpty() }
        if (words.isEmpty()) throw BookImportException("Transcript is empty after normalization.")
        return words.joinToString(" ")
    }

    fun sha256(normalized: String): String = sha256Hex(normalized)
}

/** Decodes and checks a manifest: unknown keys, identifiers, paths, track rules and the text mapping. */
object BookManifestValidator {
    private val identifier = Regex("^[A-Za-z0-9_-]{1,64}$")
    val language = Regex("^[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*$")
    private val hex64 = Regex("^[0-9a-f]{64}$")
    private val topLevelKeys =
        setOf("format", "schemaVersion", "title", "sourceLanguage", "transcript", "tracks", "textMapping")
    private val trackKeys = setOf("id", "title", "audio", "alignmentStatus", "subtitle", "textRange", "wordTimings")
    private val mappingKeys = setOf("normalization", "normalizedSHA256", "wordCount")
    private val rangeKeys = setOf("startWord", "endWord")
    private val json = Json {
        ignoreUnknownKeys = false
        explicitNulls = false
    }
    private val writer = Json {
        prettyPrint = true
        explicitNulls = false
        encodeDefaults = false
    }

    @Throws(BookImportException::class)
    fun decode(
        bytes: ByteArray,
        transcript: ByteArray? = null,
        limits: BookImportLimits = BookImportLimits.standard,
    ): BookManifest {
        if (bytes.size > limits.maximumManifestBytes) throw BookImportException("Manifest exceeds 1 MiB.")
        val root = runCatching { json.parseToJsonElement(bytes.decodeToString()) }.getOrNull() as? JsonObject
            ?: throw BookImportException("Manifest root must be an object.")
        rejectUnknown(root, topLevelKeys, "manifest")
        (root["tracks"] as? JsonArray)?.forEachIndexed { index, track ->
            val value = track as? JsonObject ?: return@forEachIndexed
            rejectUnknown(value, trackKeys, "track ${index + 1}")
            (value["textRange"] as? JsonObject)?.let { rejectUnknown(it, rangeKeys, "track ${index + 1} textRange") }
        }
        (root["textMapping"] as? JsonObject)?.let { rejectUnknown(it, mappingKeys, "textMapping") }
        val manifest = try {
            json.decodeFromString<BookManifest>(bytes.decodeToString())
        } catch (error: IllegalArgumentException) {
            throw BookImportException("Manifest JSON does not match schema v1: ${error.message}", error)
        }
        validate(manifest, transcript, limits)
        return manifest
    }

    fun encode(manifest: BookManifest): String = writer.encodeToString(manifest)

    @Suppress("ThrowsCount", "CyclomaticComplexMethod", "LongMethod")
    @Throws(BookImportException::class)
    fun validate(
        manifest: BookManifest,
        transcript: ByteArray? = null,
        limits: BookImportLimits = BookImportLimits.standard,
    ) {
        if (manifest.format != BookManifest.FORMAT_IDENTIFIER) throw BookImportException("Unknown book format.")
        if (manifest.schemaVersion != BookManifest.SCHEMA_VERSION) {
            throw BookImportException("Unsupported book schema version ${manifest.schemaVersion}.")
        }
        val title = manifest.title.trim()
        if (title.isEmpty() || title.codePointCount(0, title.length) > BookImportLimits.MAXIMUM_TITLE_SCALARS) {
            throw BookImportException("Book title must contain 1–500 Unicode scalars.")
        }
        if (manifest.sourceLanguage.toByteArray().size > BookImportLimits.MAXIMUM_LANGUAGE_BYTES ||
            !language.matches(manifest.sourceLanguage)
        ) {
            throw BookImportException("sourceLanguage must be a nonempty ASCII language tag.")
        }
        BookPaths.validate(manifest.transcript, setOf("txt"))
        if (manifest.tracks.size !in 1..limits.maximumTracks) {
            throw BookImportException("A book must contain 1–100 tracks.")
        }
        val ids = mutableSetOf<String>()
        val audioPaths = mutableSetOf<String>()
        for (track in manifest.tracks) {
            if (!identifier.matches(track.id) || !ids.add(track.id)) {
                throw BookImportException("Track IDs must be unique ASCII identifiers.")
            }
            val trackTitle = track.title.trim()
            if (trackTitle.isEmpty() || trackTitle.codePointCount(0, trackTitle.length) > BookImportLimits.MAXIMUM_TITLE_SCALARS) {
                throw BookImportException("Track ${track.id} has an invalid title.")
            }
            BookPaths.validate(track.audio, AUDIO_EXTENSIONS)
            if (!audioPaths.add(BookPaths.collisionKey(track.audio))) {
                throw BookImportException("Audio paths must be unique.")
            }
            when (track.alignmentStatus) {
                BookManifest.AlignmentStatus.UNTIMED -> if (track.subtitle != null || track.wordTimings != null) {
                    throw BookImportException("Untimed track ${track.id} must not reference subtitles.")
                }
                BookManifest.AlignmentStatus.ALIGNED, BookManifest.AlignmentStatus.REVIEW_REQUIRED -> {
                    val subtitle = track.subtitle ?: throw BookImportException("Timed track ${track.id} requires subtitles.")
                    BookPaths.validate(subtitle, SUBTITLE_EXTENSIONS)
                    track.wordTimings?.let { BookPaths.validate(it, setOf("json")) }
                }
            }
        }
        validateMapping(manifest, transcript, limits)
    }

    @Suppress("CyclomaticComplexMethod")
    private fun validateMapping(manifest: BookManifest, transcript: ByteArray?, limits: BookImportLimits) {
        val ranges = manifest.tracks.mapNotNull { it.textRange }
        if ((manifest.textMapping == null) != ranges.isEmpty() || (ranges.isNotEmpty() && ranges.size != manifest.tracks.size)) {
            throw BookImportException("textMapping and every track textRange must appear together.")
        }
        val mapping = manifest.textMapping ?: return
        if (mapping.normalization != BookTextNormalization.VERSION || !hex64.matches(mapping.normalizedSHA256) || mapping.wordCount <= 0) {
            throw BookImportException("Invalid textMapping.")
        }
        var expectedStart = 0
        for (range in ranges) {
            if (range.startWord != expectedStart || range.endWord <= range.startWord || range.endWord > mapping.wordCount) {
                throw BookImportException("Track text ranges must be contiguous half-open ranges.")
            }
            expectedStart = range.endWord
        }
        if (expectedStart != mapping.wordCount) {
            throw BookImportException("Track text ranges must cover the full transcript.")
        }
        if (transcript != null) {
            if (transcript.size > limits.maximumTranscriptBytes) {
                throw BookImportException("Transcript must be nonempty UTF-8 under 10 MB.")
            }
            val text = utf8OrNull(transcript) ?: throw BookImportException("Transcript must be nonempty UTF-8 under 10 MB.")
            val normalized = BookTextNormalization.normalize(text)
            if (normalized.split(" ").size != mapping.wordCount || BookTextNormalization.sha256(normalized) != mapping.normalizedSHA256) {
                throw BookImportException("Transcript does not match textMapping hash and word count.")
            }
        }
    }

    private fun rejectUnknown(value: JsonObject, allowed: Set<String>, context: String) {
        val unknown = value.keys - allowed
        if (unknown.isNotEmpty()) {
            throw BookImportException("Unknown $context field(s): ${unknown.sorted().joinToString(", ")}.")
        }
    }

    /** Strict UTF-8: a malformed byte sequence is a rejection, not a replacement character. */
    fun utf8OrNull(bytes: ByteArray): String? = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "wav")
    val SUBTITLE_EXTENSIONS = setOf("srt", "vtt")
}
