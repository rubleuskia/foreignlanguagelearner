package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.rubleuskia.foreignlanguagelearner.BuildConfig
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeLink
import java.util.Locale

/**
 * The YouTube iframe player of one visit to the reader (`YouTubePlayerView` on iOS): the page
 * `assets/youtube_player.html` in a `WebView`, with the `FllYouTube` JavaScript interface receiving the 200 ms samples.
 * It belongs to the view model, not to the screen: a screen built again (a rotation) shows the same player, so the
 * video neither loads again nor leaves its place, and a paused one stays paused. Only validated ids and numeric
 * positions reach the document.
 */
class YouTubePlayer(context: Context, private val videoID: String, initialPosition: Double) {
    private val application = context.applicationContext

    /** The activity while the player is on the screen, so that a player without one keeps none alive. */
    private val host = MutableContextWrapper(application)
    val playback = YouTubePlayback(initialPosition)
    private val view = WebView(host)

    /** The video was playing when the screen went away to be built again. */
    private var playsOnReturn = false

    init {
        configure(view)
        playback.page = object : YouTubePlayback.Page {
            // At once: what is posted to a view that has just left the screen waits until it is shown again.
            override fun evaluate(script: String) = view.evaluateJavascript(script, null)

            override fun load(start: Double) = this@YouTubePlayer.load(start)
        }
        view.addOnAttachStateChangeListener(Return())
        load(playback.state.value.position)
    }

    /** The screen is hidden: the video pauses, for good unless the same screen [returns] at once (a rotation). */
    fun leave(returns: Boolean) {
        if (returns) {
            playsOnReturn = playsOnReturn || playback.state.value.isPlaying
        } else {
            playsOnReturn = false
            playback.pause()
        }
    }

    /** The player's view for a screen in [context], taken from the screen that showed it before. */
    fun attach(context: Context): View {
        host.baseContext = context
        (view.parent as? ViewGroup)?.removeView(view)
        return view
    }

    fun detach() {
        host.baseContext = application
    }

    /** The end of the visit. */
    fun release() {
        playback.page = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    /** YouTube pauses a video whose page is hidden, even for the moment of a rotation; back in a window it goes on. */
    private inner class Return : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            if (!playsOnReturn) return
            playsOnReturn = false
            // After the page has learned that it is visible, which follows this call.
            view.post { playback.play() }
        }

        override fun onViewDetachedFromWindow(view: View) = Unit
    }

    private fun load(start: Double) {
        if (YouTubeLink.videoID(YouTubeLink.watchURL(videoID)) != videoID) return
        view.loadDataWithBaseURL(PLAYER_ORIGIN, playerPage(application, videoID, start), "text/html", "utf-8", null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(view: WebView) {
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.mediaPlaybackRequiresUserGesture = false
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        // The page is black: no white flash before it is there.
        view.setBackgroundColor(Color.BLACK)
        view.webViewClient = PlayerClient(playback)
        view.addJavascriptInterface(PlayerBridge(playback), BRIDGE_NAME)
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
    }
}

/** The bridge the page calls; WebView invokes it on a background thread. */
private class PlayerBridge(private val playback: YouTubePlayback) {
    @JavascriptInterface
    fun post(json: String) = playback.receive(json)
}

/** Only the player document and YouTube's own frames load; links the player opens are dropped. */
internal class PlayerClient(private val playback: YouTubePlayback) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        !request.url.toString().startsWith(PLAYER_ORIGIN)

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError?) {
        if (isPlayerPart(request.url)) playback.loadFailed()
    }

    /** What the video cannot play without: the iframe API, the frame with the video and the player's code. */
    private fun isPlayerPart(url: Uri): Boolean =
        url.host == PLAYER_HOST && PLAYER_PATHS.any { url.path.orEmpty().startsWith(it) }
}

/** The page with the placeholders filled; the Node test `Tests/YouTubeAndroidPlayback.test.cjs` fills them the same way. */
internal fun playerPage(context: Context, videoID: String, start: Double): String {
    val initial = if (start.isFinite()) start.coerceIn(0.0, YouTubeLink.MAXIMUM_DURATION) else 0.0
    val template = context.assets.open(PLAYER_ASSET).use { it.readBytes().decodeToString() }
    return template
        .replace("__VIDEO_ID__", videoID)
        .replace("__START_INT__", initial.toInt().toString())
        .replace("__START__", String.format(Locale.ROOT, "%.3f", initial))
}

private const val BRIDGE_NAME = "FllYouTube"
private const val PLAYER_ASSET = "youtube_player.html"
private const val PLAYER_ORIGIN = "https://com.rubleuskia.foreignlanguagelearner"
private const val PLAYER_HOST = "www.youtube.com"
private val PLAYER_PATHS = listOf("/iframe_api", "/embed/", "/s/player/")
