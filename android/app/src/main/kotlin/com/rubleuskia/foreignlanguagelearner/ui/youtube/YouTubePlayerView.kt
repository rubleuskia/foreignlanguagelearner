package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import com.rubleuskia.foreignlanguagelearner.BuildConfig
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeImport
import java.util.Locale

/**
 * The YouTube iframe player in a `WebView` (`YouTubePlayerView` on iOS): the page `assets/youtube_player.html`
 * with the validated video id and the saved position interpolated, the `FllYouTube` JavaScript interface receiving
 * the 200 ms samples. Only validated ids and numeric positions reach the document.
 */
@Composable
fun YouTubePlayerView(videoID: String, start: Double, playback: YouTubePlayback, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { context -> createPlayerWebView(context, videoID, start, playback) },
        modifier = modifier.testTag("youtube.player"),
    )
    DisposableEffect(playback) {
        onDispose {
            playback.pause()
            playback.evaluate = null
        }
    }
}

/** The bridge the page calls; WebView invokes it on a background thread. */
private class PlayerBridge(private val playback: YouTubePlayback) {
    @JavascriptInterface
    fun post(json: String) = playback.receive(json)
}

/** Only the player document and YouTube's own frames load; links the player opens are dropped. */
private class PlayerClient : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        !request.url.toString().startsWith(PLAYER_ORIGIN)
}

@SuppressLint("SetJavaScriptEnabled")
private fun createPlayerWebView(
    context: Context,
    videoID: String,
    start: Double,
    playback: YouTubePlayback,
): WebView {
    val view = WebView(context)
    view.settings.javaScriptEnabled = true
    view.settings.domStorageEnabled = true
    view.settings.mediaPlaybackRequiresUserGesture = false
    view.isVerticalScrollBarEnabled = false
    view.isHorizontalScrollBarEnabled = false
    view.webViewClient = PlayerClient()
    view.addJavascriptInterface(PlayerBridge(playback), BRIDGE_NAME)
    if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
    playback.evaluate = { script -> view.post { view.evaluateJavascript(script, null) } }
    if (YouTubeImport.videoID(YouTubeImport.watchURL(videoID)) == videoID) {
        view.loadDataWithBaseURL(PLAYER_ORIGIN, playerPage(context, videoID, start), "text/html", "utf-8", null)
    }
    return view
}

/** The page with the placeholders filled; the Node test `Tests/YouTubeAndroidPlayback.test.cjs` fills them the same way. */
internal fun playerPage(context: Context, videoID: String, start: Double): String {
    val initial = if (start.isFinite()) start.coerceIn(0.0, YouTubeImport.MAXIMUM_DURATION) else 0.0
    val template = context.assets.open(PLAYER_ASSET).use { it.readBytes().decodeToString() }
    return template
        .replace("__VIDEO_ID__", videoID)
        .replace("__START_INT__", initial.toInt().toString())
        .replace("__START__", String.format(Locale.ROOT, "%.3f", initial))
}

private const val BRIDGE_NAME = "FllYouTube"
private const val PLAYER_ASSET = "youtube_player.html"
private const val PLAYER_ORIGIN = "https://com.rubleuskia.foreignlanguagelearner"
