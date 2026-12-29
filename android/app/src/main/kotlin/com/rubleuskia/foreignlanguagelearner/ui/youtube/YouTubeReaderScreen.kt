package com.rubleuskia.foreignlanguagelearner.ui.youtube

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.reader.DockAudioState
import com.rubleuskia.foreignlanguagelearner.reader.ReaderDictionaryToast
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSelectionDock
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSelectionModel
import com.rubleuskia.foreignlanguagelearner.reader.ReaderVocabulary
import com.rubleuskia.foreignlanguagelearner.reader.VerticalTranscript
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.closePage
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.isCompactHeight
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import com.rubleuskia.foreignlanguagelearner.ui.reader.SelectionExplanationSheet

/**
 * `YouTubeReaderView`: the iframe player, the hints for a blocked autoplay or a player error, the play/pause and
 * ±10 s bar, and the vertical transcript following the active cue. Selecting pauses the
 * video; the dock's dictionary buttons go through the view model's `ReaderSelectionActions`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YouTubeReaderScreen(navController: NavController, viewModel: YouTubeReaderViewModel = hiltViewModel()) {
    val content by viewModel.content.collectAsStateWithLifecycle()
    val shownPlayer by produceState<YouTubePlayer?>(null, viewModel) { value = viewModel.player() }
    val selection = viewModel.selection.model
    val current = content
    val player = shownPlayer
    val openTranslationHelp = { navController.openPage(Route.TranslationHelp) }
    Column(Modifier.fillMaxSize().testTag("youtube.reader")) {
        TopAppBar(
            title = {
                Text(
                    current?.item?.title.orEmpty(),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("reader.title"),
                )
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            // The shell's scaffold already applies the window insets around the NavHost.
            windowInsets = WindowInsets(0),
            navigationIcon = {
                IconButton(onClick = { navController.closePage() }, modifier = Modifier.testTag("nav.back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                }
            },
        )
        if (current != null && player != null) {
            ReaderBody(current, player, selection, viewModel, openTranslationHelp)
        }
    }
    ReaderLifecycle(viewModel)
    SelectionExplanationSheet(
        viewModel.selection,
        onOpenTranslationHelp = openTranslationHelp,
        onSignIn = { navController.openPage(Route.Account) },
    )
    val message by viewModel.message.collectAsStateWithLifecycle()
    MessageAlert(stringResource(R.string.dictionary), message?.resolve(), onDismiss = viewModel::dismissMessage)
}

@Composable
private fun ReaderBody(
    content: YouTubeReaderContent,
    player: YouTubePlayer,
    selection: ReaderSelectionModel,
    viewModel: YouTubeReaderViewModel,
    openTranslationHelp: () -> Unit,
) {
    val playback = player.playback
    val state by playback.state.collectAsStateWithLifecycle()
    YouTubeReaderLayout(
        video = { YouTubePlayerView(player) },
        controls = {
            PlaybackHints(state, onRetry = playback::retry)
            PlaybackBar(state.isPlaying, playback)
        },
        text = { ReaderText(content, playback, selection, viewModel, openTranslationHelp) },
    )
}

@Composable
internal fun PlaybackHints(state: YouTubePlayback.State, onRetry: () -> Unit) {
    state.errorCode?.let { code ->
        Text(
            stringResource(R.string.youtube_cannot_play_this_video_here_d_it_may_be_unavailable, code),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("youtube.player-error"),
        )
    }
    if (state.loadFailed) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.the_video_needs_an_internet_connection_the_subtitles_can_be),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("youtube.unreachable"),
            )
            TextButton(onClick = onRetry, modifier = Modifier.testTag("youtube.retry")) {
                Text(stringResource(R.string.retry))
            }
        }
    }
    if (state.autoplayBlocked) {
        Text(
            stringResource(R.string.tap_play_in_the_video_to_continue_from_your_saved_position),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("youtube.autoplay-hint"),
        )
    }
}

@Composable
private fun ReaderText(
    content: YouTubeReaderContent,
    playback: YouTubePlayback,
    selection: ReaderSelectionModel,
    viewModel: YouTubeReaderViewModel,
    openTranslationHelp: () -> Unit,
) {
    val state by playback.state.collectAsStateWithLifecycle()
    val dock by viewModel.dock.collectAsStateWithLifecycle()
    val item = content.item
    var following by rememberSaveable(item.resourceRevision) { mutableStateOf(true) }
    var followGeneration by remember(content) { mutableIntStateOf(0) }
    val density = LocalDensity.current
    var dockHeight by remember { mutableStateOf(0.dp) }
    val context = LocalContext.current
    Box(Modifier.fillMaxSize()) {
        VerticalTranscript(
            text = content.text,
            vocabulary = ReaderVocabulary(language = item.sourceLanguageCode),
            activeCue = content.document.activeSegment(state.position),
            audioOffset = content.document.startedSegment(state.position)?.let { content.document.ranges[it].location },
            following = following,
            followGeneration = followGeneration,
            onFollowingChanged = { following = it },
            onFollowAudio = {
                following = true
                followGeneration += 1
            },
            initialReadingOffset = viewModel.readingOffset ?: item.readingCharacterOffset,
            onReadingOffsetChanged = { viewModel.onReadingOffsetChanged(it, following) },
            initialSelection = selection.selection?.range,
            selectionClearGeneration = selection.clearGeneration,
            onSelectionChange = viewModel.selection::update,
            onSelectionBegan = {
                playback.pause()
                following = false
            },
            coveredBottom = if (selection.selection == null) 0.dp else dockHeight,
        )
        selection.toast?.let { toast ->
            ReaderDictionaryToast(
                toast = toast,
                failure = localizedMessage(toast.failure),
                onUndo = viewModel.selection::undo,
                onLearnHow = {
                    viewModel.selection.dismissToast()
                    openTranslationHelp()
                },
                onDismiss = viewModel.selection::dismissToast,
                modifier = Modifier.align(Alignment.TopCenter).padding(16.dp),
            )
        }
        selection.selection?.let { selected ->
            ReaderSelectionDock(
                selection = selected,
                quickTranslation = dock.quickTranslation,
                inDictionary = dock.inDictionary,
                canAdd = dock.canAdd,
                audio = null as DockAudioState?,
                onAdd = viewModel.selection::add,
                onExplain = viewModel.selection::explain,
                onListen = {},
                onSentence = viewModel.selection::sentence,
                onCopy = { copy(context, selected.text) },
                onClose = viewModel.selection::clear,
                onDownloadLanguages = viewModel.selection::downloadLanguages,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { dockHeight = with(density) { it.height.toDp() } }
                    .padding(12.dp),
                compact = isCompactHeight(),
            )
        }
    }
}

@Composable
private fun PlaybackBar(isPlaying: Boolean, playback: YouTubePlayback) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("youtube.bar"),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { playback.seekBy(-SEEK_SECONDS) }, modifier = Modifier.testTag("player.back")) {
            Icon(Icons.Filled.Replay10, contentDescription = stringResource(R.string.back_10_seconds))
        }
        IconButton(
            onClick = { if (isPlaying) playback.pause() else playback.play() },
            modifier = Modifier.testTag("player.play"),
        ) {
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (isPlaying) R.string.pause else R.string.play),
            )
        }
        IconButton(onClick = { playback.seekBy(SEEK_SECONDS) }, modifier = Modifier.testTag("player.forward")) {
            Icon(Icons.Filled.Forward10, contentDescription = stringResource(R.string.forward_10_seconds))
        }
    }
}

/** Reading time counts while the screen is on; leaving the foreground or the screen saves the position and pauses. */
@Composable
private fun ReaderLifecycle(viewModel: YouTubeReaderViewModel) {
    val owner = LocalLifecycleOwner.current
    val activity = LocalActivity.current
    DisposableEffect(owner, viewModel) {
        val stop = { viewModel.stopReading(returns = activity?.isChangingConfigurations == true) }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.startReading()
                Lifecycle.Event.ON_STOP -> stop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            stop()
        }
    }
}

private fun copy(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("text", text))
}

private const val SEEK_SECONDS = 10
