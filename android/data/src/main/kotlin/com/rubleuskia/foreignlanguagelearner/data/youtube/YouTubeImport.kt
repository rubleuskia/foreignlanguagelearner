package com.rubleuskia.foreignlanguagelearner.data.youtube

import com.rubleuskia.foreignlanguagelearner.core.json.UuidSerializer
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptParseException
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID

/** The subtitles `Shared/YouTubeCapture.js` returns for one video; the same JSON as `YouTubeImport` on iOS. */
@Serializable
data class YouTubeImport(
    @Serializable(with = UuidSerializer::class) val id: UUID = UUID.randomUUID(),
    val videoID: String,
    val title: String,
    val language: String,
    val duration: Double,
    val cues: List<Cue>,
) {
    @Serializable
    data class Cue(val start: Double, val end: Double, val text: String)

    /** The cues as the library stores them. */
    val segments: List<TranscriptSegment> get() = cues.map { TranscriptSegment(it.start, it.end, it.text) }

    /** `https://www.youtube.com/watch?v=<id>`, the source URL recorded on the item. */
    val watchURL: String get() = watchURL(videoID)

    /** The language the library item gets: the primary subtag of the subtitle track (`en` of `en-US`). */
    val primaryLanguage: String get() = language.substringBefore('-')

    /** The same checks as `YouTubeImport.validated()` on iOS, in the same order; the limits are shared. */
    @Suppress("ThrowsCount", "CyclomaticComplexMethod")
    @Throws(YouTubeImportException::class)
    fun validated(): YouTubeImport {
        if (videoID(watchURL) != videoID) throw YouTubeImportException(Failure.INVALID)
        if (SwiftText.trimWhitespaceAndNewlines(title).isEmpty() || title.length > MAXIMUM_TITLE_LENGTH) {
            throw YouTubeImportException(Failure.INVALID)
        }
        if (!languagePattern.matches(language)) throw YouTubeImportException(Failure.INVALID)
        if (!duration.isFinite() || duration <= 0 || duration > MAXIMUM_DURATION) {
            throw YouTubeImportException(
                Failure.INVALID,
            )
        }
        if (cues.isEmpty() || cues.size > MAXIMUM_CUES) throw YouTubeImportException(Failure.INVALID)
        var previous = Double.NEGATIVE_INFINITY
        var length = 0L
        for (cue in cues) {
            length += cue.text.toByteArray(Charsets.UTF_8).size
            val timed = cue.start.isFinite() && cue.end.isFinite() && cue.start >= 0 && cue.start >= previous &&
                cue.end > cue.start && cue.end <= duration + 1
            if (!timed || SwiftText.trimWhitespaceAndNewlines(cue.text).isEmpty() || length > MAXIMUM_TEXT_BYTES) {
                throw YouTubeImportException(Failure.INVALID)
            }
            previous = cue.start
        }
        return this
    }

    enum class Failure(val message: String) {
        INVALID("The YouTube subtitles are invalid or exceed the supported limits."),
    }

    companion object {
        const val MAXIMUM_TITLE_LENGTH = 500
        const val MAXIMUM_DURATION = 86_400.0
        const val MAXIMUM_CUES = 100_000
        const val MAXIMUM_TEXT_BYTES = 5_000_000L

        /** The largest capture the bridge accepts, as the iOS share extension and browser session do. */
        const val MAXIMUM_CAPTURE_LENGTH = 10_000_000

        private val idPattern = Regex("[A-Za-z0-9_-]{11}")
        private val languagePattern = Regex("[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8})*")
        private val watchHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com")
        private val json = Json { ignoreUnknownKeys = true }

        fun watchURL(videoID: String): String = "https://www.youtube.com/watch?v=$videoID"

        /**
         * The 11-character id of an HTTPS YouTube video link: `youtu.be/<id>`, `/watch?v=<id>`, `/shorts/<id>`,
         * `/embed/<id>` on `youtube.com`, `www.` or `m.`; anything else, including look-alike hosts, is null.
         */
        @Suppress("ReturnCount")
        fun videoID(value: String): String? {
            val url = try {
                URI(SwiftText.trimWhitespaceAndNewlines(value))
            } catch (_: URISyntaxException) {
                return null
            }
            if (url.scheme != "https") return null
            val host = url.host?.lowercase(Locale.ROOT) ?: return null
            val parts = url.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
            val id = when {
                host == "youtu.be" -> parts.firstOrNull()
                host in watchHosts -> when {
                    url.rawPath == "/watch" -> queryValue(url.rawQuery, "v")
                    parts.size == 2 && parts[0] in setOf("shorts", "embed") -> parts[1]
                    else -> null
                }
                else -> null
            } ?: return null
            return id.takeIf(idPattern::matches)
        }

        /**
         * Parses what `captureYouTube()` returned: a JSON `{ "error": "…" }` becomes a [TranscriptParseException]
         * with that message (the iOS behaviour), anything else is decoded and validated.
         */
        @Throws(TranscriptParseException::class, YouTubeImportException::class)
        fun fromCapture(text: String): YouTubeImport {
            if (text.length > MAXIMUM_CAPTURE_LENGTH) throw YouTubeImportException(Failure.INVALID)
            val failure = runCatching { json.decodeFromString(CaptureFailure.serializer(), text) }.getOrNull()
            failure?.error?.let { throw TranscriptParseException(it) }
            val value = runCatching { json.decodeFromString(serializer(), text) }
                .getOrElse { throw YouTubeImportException(Failure.INVALID) }
            return value.validated()
        }

        private fun queryValue(query: String?, name: String): String? = query?.split('&')
            ?.map { it.substringBefore('=') to it.substringAfter('=', "") }
            ?.firstOrNull { it.first == name }
            ?.second
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
    }
}

/** `YouTubeImport.Failure` as an exception; the message is the English key the UI localizes. */
class YouTubeImportException(val failure: YouTubeImport.Failure) : Exception(failure.message)

@Serializable
private data class CaptureFailure(val error: String? = null)
