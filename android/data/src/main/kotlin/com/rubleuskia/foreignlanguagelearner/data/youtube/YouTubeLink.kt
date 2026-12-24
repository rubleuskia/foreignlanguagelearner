package com.rubleuskia.foreignlanguagelearner.data.youtube

import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.util.Locale

/** The identity of a saved YouTube video. Adding videos is withdrawn; see `docs/YOUTUBE_IMPORT.md`. */
object YouTubeLink {
    /** The longest video the reader plays, in seconds. */
    const val MAXIMUM_DURATION = 86_400.0

    private val idPattern = Regex("[A-Za-z0-9_-]{11}")
    private val watchHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com")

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

    private fun queryValue(query: String?, name: String): String? = query?.split('&')
        ?.map { it.substringBefore('=') to it.substringAfter('=', "") }
        ?.firstOrNull { it.first == name }
        ?.second
        ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
}
