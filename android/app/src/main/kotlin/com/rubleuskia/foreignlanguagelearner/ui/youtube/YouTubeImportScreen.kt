package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.BuildConfig
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeBrowserPolicy
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeImport
import com.rubleuskia.foreignlanguagelearner.ui.common.languageName
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText

/** `YouTubeImportView`: the link form, the capture browser with "Get subtitles", the review and the save. */
@Composable
fun YouTubeImportScreen(navController: NavController, viewModel: YouTubeImportViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) { if (state.done) navController.popBackStack() }
    Column(Modifier.fillMaxSize().testTag("youtube.import")) {
        when (val stage = state.stage) {
            is YouTubeImportStage.Review -> ReviewSection(state, stage.payload, viewModel, Modifier.weight(1f))
            is YouTubeImportStage.Browser -> BrowserSection(stage.videoID, state.busy, viewModel, Modifier.weight(1f))
            YouTubeImportStage.Link -> LinkSection(state, viewModel, Modifier.weight(1f))
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("youtube.busy"))
        localizedMessage(state.error)?.let { message ->
            Text(
                message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp).testTag("youtube.error"),
            )
        }
    }
}

@Composable
private fun LinkSection(state: YouTubeImportUiState, viewModel: YouTubeImportViewModel, modifier: Modifier) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.youtube_video), style = MaterialTheme.typography.titleMedium)
        val link = rememberFieldText(state.link, viewModel::setLink)
        OutlinedTextField(
            value = link.text,
            onValueChange = link::edit,
            label = { Text(stringResource(R.string.paste_youtube_link)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("youtube.link"),
        )
        Button(onClick = viewModel::open, modifier = Modifier.testTag("youtube.open")) {
            Text(stringResource(R.string.open_video))
        }
        OutlinedButton(onClick = viewModel::browse, modifier = Modifier.testTag("youtube.browse")) {
            Icon(Icons.Filled.Search, contentDescription = null)
            Text(stringResource(R.string.open_youtube), Modifier.padding(start = 8.dp))
        }
        Text(
            stringResource(R.string.android_youtube_share_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BrowserSection(videoID: String?, busy: Boolean, viewModel: YouTubeImportViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val session = remember(videoID) { YouTubeCaptureSession(context, videoID, viewModel) }
    Column(modifier) {
        Text(
            stringResource(R.string.play_the_video_and_enable_subtitles_in_the_desired_language),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        AndroidView(
            factory = { session.webView },
            onRelease = { session.release() },
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("youtube.browser"),
        )
        Button(
            onClick = {
                viewModel.captureStarted()
                session.capture()
            },
            enabled = !busy,
            modifier = Modifier.padding(16.dp).testTag("youtube.capture"),
        ) {
            Text(stringResource(R.string.get_subtitles))
        }
    }
}

@Composable
private fun ReviewSection(
    state: YouTubeImportUiState,
    payload: YouTubeImport,
    viewModel: YouTubeImportViewModel,
    modifier: Modifier,
) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(payload.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("youtube.title"))
        Text(pluralStringResource(R.plurals.d_subtitle_segments, payload.cues.count(), payload.cues.count()))
        Text(
            stringResource(R.string.captured_subtitles, languageName(payload.language)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            onClick = viewModel::chooseDifferent,
            enabled = !state.busy,
            modifier = Modifier.testTag("youtube.choose-different"),
        ) {
            Text(stringResource(R.string.choose_different_subtitles))
        }
        Text(
            stringResource(R.string.to_change_the_language_choose_subtitles_in_the_youtube),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(stringResource(R.string.the_video_streams_from_youtube_the_transcript_is_saved_on))
        Button(onClick = viewModel::save, enabled = state.canSave, modifier = Modifier.testTag("youtube.save")) {
            Text(
                stringResource(
                    if (state.replacingItemID == null) R.string.add_to_library else R.string.replace_subtitles,
                ),
            )
        }
    }
}

/**
 * The capture browser (`YouTubeBrowserSession` on iOS): `m.youtube.com` in a `WebView` limited to the allowlist of
 * [YouTubeBrowserPolicy], `Shared/YouTubeCapture.js` (copied into the assets at build time) injected when a page
 * starts, and "Get subtitles" running `captureYouTube()` whose JSON comes back through the `FllYouTubeCapture`
 * JavaScript interface. Signed subtitle URLs and the browser state stay on the page.
 */
private class YouTubeCaptureSession(context: Context, videoID: String?, private val viewModel: YouTubeImportViewModel) {
    private val script: String = context.assets.open(CAPTURE_ASSET).use { it.readBytes().decodeToString() }
    val webView: WebView = createWebView(context)

    init {
        webView.loadUrl(YouTubeBrowserPolicy.startURL(videoID))
    }

    fun capture() {
        webView.evaluateJavascript("$script\ncaptureYouTube().then(r => $BRIDGE_NAME.post(JSON.stringify(r)));", null)
    }

    fun release() {
        webView.stopLoading()
        webView.removeJavascriptInterface(BRIDGE_NAME)
        webView.destroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(context: Context): WebView {
        val view = WebView(context)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.mediaPlaybackRequiresUserGesture = false
        view.webViewClient = CaptureClient(script)
        view.addJavascriptInterface(CaptureBridge(viewModel), BRIDGE_NAME)
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        return view
    }

    private class CaptureBridge(private val viewModel: YouTubeImportViewModel) {
        @JavascriptInterface
        fun post(json: String) = viewModel.captureFinished(json)
    }

    private class CaptureClient(private val script: String) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            !YouTubeBrowserPolicy.allows(request.url.toString())

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            // The observer of `/api/timedtext` requests must exist before the player loads a subtitle track.
            view.evaluateJavascript(script, null)
        }
    }

    private companion object {
        const val CAPTURE_ASSET = "YouTubeCapture.js"
        const val BRIDGE_NAME = "FllYouTubeCapture"
    }
}
