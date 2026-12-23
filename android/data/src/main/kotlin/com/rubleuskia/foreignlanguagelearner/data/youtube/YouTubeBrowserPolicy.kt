package com.rubleuskia.foreignlanguagelearner.data.youtube

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/**
 * Where the in-app capture browser may go, the navigation policy of `YouTubeBrowserSession` on iOS: HTTPS pages
 * of `youtube.com`, its subdomains and Google's consent page. Every other navigation is cancelled.
 */
object YouTubeBrowserPolicy {
    const val HOME = "https://m.youtube.com/"
    private const val CONSENT_HOST = "consent.google.com"
    private const val YOUTUBE_HOST = "youtube.com"

    /** The page the browser opens: the mobile watch page of [videoID], or the mobile home page without one. */
    fun startURL(videoID: String?): String = videoID?.let { "https://m.youtube.com/watch?v=$it" } ?: HOME

    fun allows(url: String): Boolean {
        val parsed = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return false
        }
        if (parsed.scheme != "https") return false
        val host = parsed.host?.lowercase(Locale.ROOT) ?: return false
        return host == YOUTUBE_HOST || host.endsWith(".$YOUTUBE_HOST") || host == CONSENT_HOST
    }
}
