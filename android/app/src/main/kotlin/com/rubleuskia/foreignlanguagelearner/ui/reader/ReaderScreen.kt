package com.rubleuskia.foreignlanguagelearner.ui.reader

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingScope
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController
import com.rubleuskia.foreignlanguagelearner.reader.BookPagedTranscript
import com.rubleuskia.foreignlanguagelearner.reader.ParallelTextCallbacks
import com.rubleuskia.foreignlanguagelearner.reader.ParallelTextOptions
import com.rubleuskia.foreignlanguagelearner.reader.ReaderDictionaryToast
import com.rubleuskia.foreignlanguagelearner.reader.ReaderDisplayMenu
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextLayout
import com.rubleuskia.foreignlanguagelearner.reader.VerticalTranscript
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.closePage
import com.rubleuskia.foreignlanguagelearner.ui.common.allowsParallelColumns
import com.rubleuskia.foreignlanguagelearner.ui.common.anchor
import com.rubleuskia.foreignlanguagelearner.ui.common.isCompactHeight
import com.rubleuskia.foreignlanguagelearner.ui.common.isWideWindow
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.ReaderOnboardingTip
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import com.rubleuskia.foreignlanguagelearner.ui.tour.GuidedTour
import com.rubleuskia.foreignlanguagelearner.ui.tour.ReaderTourHost

/**
 * The reader (`BookReaderView` + `ReaderLayoutView` on iOS): the transcript of the active chapter or the full
 * text, the playback bar, the chapter picker, the "Aa" menu and the selection dock. In landscape and on a wide
 * window (tablets, from 800 dp) the player (or the video) sits beside the text; a book without audio shows the
 * text alone. While a selection exists the dock takes the player's place (`readerSelectionDock` on iOS overlays
 * the player bar), so the selected words and the handles stay visible; a book without audio shows it over the
 * bottom of the text. The first-run tour and the reading tip are hosted here; their state lives in `ui/tour`
 * and `ui/onboarding`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(navController: NavController, viewModel: ReaderViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ReaderLifecycle(viewModel)
    KeepScreenOn()
    val requestPlayback = rememberPlaybackStarter(viewModel)
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val sidePlayer = landscape || isWideWindow()
    val compactHeight = isCompactHeight()
    val isTutorialBook = state.item?.builtinLibraryID == GuidedTour.BOOK_ID && state.hasText
    val selection = viewModel.selection.model.selection
    val selecting = selection != null
    var dockOverText by remember { mutableStateOf(0.dp) }
    val openTranslationHelp = { navController.openPage(Route.TranslationHelp) }
    val openAccount = { navController.openPage(Route.Account) }

    ReaderTourHost(isTutorialBook = isTutorialBook, hasSelection = selecting) {
        Scaffold(
            // The shell's scaffold already applies the window insets around the NavHost.
            contentWindowInsets = WindowInsets(0),
            topBar = {
                ReaderTopBar(
                    state = state,
                    onBack = { navController.closePage() },
                    onChapters = viewModel::openChapterPicker,
                    onFiles = { navController.openPage(Route.BookFiles(viewModel.itemID.toString())) },
                    viewModel = viewModel,
                )
            },
        ) { padding ->
            when {
                state.missing -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.transcript_unavailable))
                }
                sidePlayer && state.hasAudio -> Row(Modifier.fillMaxSize().padding(padding)) {
                    if (state.isVideo) {
                        VideoSurface(viewModel.player, Modifier.fillMaxHeight().width(VIDEO_LANDSCAPE_WIDTH))
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        if (!compactHeight) {
                            ReaderOnboardingTip(state, selecting, isTutorialBook, Modifier.padding(horizontal = 8.dp))
                        }
                        ReaderBody(
                            state,
                            viewModel,
                            openTranslationHelp,
                            openAccount,
                            Modifier.weight(1f).fillMaxWidth(),
                            hostsDock = false,
                        )
                    }
                    Column(
                        Modifier.width(SIDE_PLAYER_WIDTH).fillMaxHeight(),
                        verticalArrangement = Arrangement.Bottom,
                    ) {
                        if (selection != null) {
                            SelectionDock(selection, state, viewModel, Modifier.padding(12.dp), compact = compactHeight)
                        } else {
                            PlayerBar(state, viewModel, requestPlayback, compact = true)
                        }
                    }
                }
                else -> Column(Modifier.fillMaxSize().padding(padding)) {
                    if (state.isVideo) {
                        VideoSurface(
                            viewModel.player,
                            Modifier.fillMaxWidth().height(VIDEO_PORTRAIT_HEIGHT),
                        )
                    }
                    // The reading tip sits above the text, as the top inset of `BookReaderView`; not on a phone on its side.
                    if (!compactHeight) {
                        ReaderOnboardingTip(state, selecting, isTutorialBook, Modifier.padding(horizontal = 8.dp))
                    }
                    ReaderBody(
                        state,
                        viewModel,
                        openTranslationHelp,
                        openAccount,
                        Modifier.weight(1f).fillMaxWidth(),
                        hostsDock = !state.hasAudio,
                        coveredBottom = dockOverText,
                    )
                    if (state.hasAudio) {
                        PlayerSlot(state, viewModel, requestPlayback, selection, onCoversText = { dockOverText = it })
                    }
                }
            }
        }
    }
    ReaderDialogs(state, viewModel)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderTopBar(
    state: ReaderUiState,
    onBack: () -> Unit,
    onChapters: () -> Unit,
    onFiles: () -> Unit,
    viewModel: ReaderViewModel,
) {
    val chapterTitle = state.activeTrack?.title ?: stringResource(R.string.chapters)
    TopAppBar(
        title = {
            Text(
                state.item?.title.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        windowInsets = WindowInsets(0),
        navigationIcon = {
            IconButton(onClick = onBack, modifier = Modifier.testTag("nav.back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
        },
        actions = {
            if (state.tracks.size > 1) {
                IconButton(
                    onClick = onChapters,
                    modifier = Modifier
                        .semantics { contentDescription = chapterTitle }
                        .testTag("reader.choose-chapter")
                        .anchor("reader.choose-chapter"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.List, contentDescription = null)
                }
            }
            ReaderDisplayMenu(
                fontScale = state.settings.fontScale,
                onFontScaleChange = viewModel::setFontScale,
                layout = state.layout,
                onLayoutChange = viewModel::setLayout,
                showsNewWords = state.settings.showsNewWords,
                onShowsNewWordsChange = viewModel::setShowsNewWords,
                parallelText = ParallelTextOptions(
                    mode = state.autoTranslation.mode,
                    onlyNewWords = state.settings.parallelTextOnlyNewWords,
                    audioFirst = state.settings.parallelTextAudioFirst,
                    prefetch = state.settings.parallelTextPrefetch,
                    allowsColumns = allowsParallelColumns(),
                ),
                parallelTextCallbacks = ParallelTextCallbacks(
                    onModeChange = viewModel::setParallelTextMode,
                    onOnlyNewWordsChange = viewModel::setOnlyNewWords,
                    onAudioFirstChange = viewModel::setAudioFirst,
                    onPrefetchChange = viewModel::setPrefetch,
                ),
            )
            OverflowMenu(state, viewModel, onFiles)
        },
    )
}

private val zipTypes = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")

/** "Report a sync issue" (the `syncReportButton` of the iOS player bar), completion, "Update phrase audio", "Book files". */
@Composable
private fun OverflowMenu(state: ReaderUiState, viewModel: ReaderViewModel, onFiles: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val resolver = LocalContext.current.contentResolver
    val pickTimings = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.updateWordTimings(ImportSource.of(resolver, uri))
    }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag("reader.actions").anchor("reader.actions"),
        ) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.more))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (state.reportsSync && state.mode == ReadingMode.TRACK && state.activeTrackTimed) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.report_a_sync_issue)) },
                    onClick = {
                        expanded = false
                        viewModel.reportSyncIssue()
                    },
                    modifier = Modifier.testTag("reader.report-sync"),
                )
            }
            state.chapterScope?.let { scope ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.mark_chapter_read_57b7b0f2)) },
                    onClick = {
                        expanded = false
                        viewModel.requestCompletion(scope)
                    },
                    enabled = !state.completing && state.activeTrack?.isCompleted != true,
                    modifier = Modifier.testTag("reader.complete-chapter"),
                )
            }
            if (state.hasText) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.mark_whole_book_read_0755ef38)) },
                    onClick = {
                        expanded = false
                        viewModel.requestCompletion(ReadingScope.Book)
                    },
                    enabled = !state.completing && state.item?.isBookCompleted != true,
                    modifier = Modifier.testTag("reader.complete-book"),
                )
            }
            if (state.item?.tracks?.isNotEmpty() == true) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.update_phrase_audio)) },
                    onClick = {
                        expanded = false
                        viewModel.stopPlayback()
                        pickTimings.launch(zipTypes)
                    },
                    enabled = !state.updatingWordTimings,
                    modifier = Modifier.testTag("reader.update-phrase-audio"),
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.book_files)) },
                onClick = {
                    expanded = false
                    onFiles()
                },
                modifier = Modifier.testTag("reader.book-files"),
            )
        }
    }
}

/** The transcript with the selection dock and the dictionary toast over it. */
@Composable
private fun ReaderBody(
    state: ReaderUiState,
    viewModel: ReaderViewModel,
    openTranslationHelp: () -> Unit,
    openAccount: () -> Unit,
    modifier: Modifier,
    /** Whether the dock overlays the bottom of the text here; with a player it takes the player's slot instead. */
    hostsDock: Boolean,
    /** How much of the bottom of the text a dock in the player's slot covers. */
    coveredBottom: Dp = 0.dp,
) {
    val model = viewModel.selection.model
    val density = LocalDensity.current
    var ownDockHeight by remember { mutableStateOf(0.dp) }
    val dockCover = when {
        model.selection == null -> 0.dp
        hostsDock -> ownDockHeight
        else -> coveredBottom
    }
    Box(modifier.anchor("reader.text")) {
        val text = state.text
        when {
            state.transcriptError != null -> Column(Modifier.align(Alignment.Center).padding(24.dp)) {
                Text(stringResource(R.string.transcript_unavailable), style = MaterialTheme.typography.titleMedium)
                Text(localizedMessage(state.transcriptError).orEmpty(), style = MaterialTheme.typography.bodyMedium)
            }
            text == null -> Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator()
                Text(stringResource(R.string.loading_transcript), modifier = Modifier.padding(top = 12.dp))
            }
            else -> Column(Modifier.fillMaxSize()) {
                AutoTranslationStatus(state.autoTranslation, viewModel::retryAutoTranslation)
                if (state.hasAudio && state.mode == ReadingMode.FULL && state.tracks.isNotEmpty()) {
                    Text(
                        stringResource(R.string.no_timed_transcript_for_this_track),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("reader.untimed"),
                    )
                }
                // A chapter chosen from the list starts over even when it is the one already open.
                key(state.chapterGeneration) {
                    Transcript(state, viewModel, dockCover, Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
        model.toast?.let { toast ->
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
        if (hostsDock) {
            model.selection?.let { selection ->
                SelectionDock(
                    selection,
                    state,
                    viewModel,
                    Modifier
                        .align(Alignment.BottomCenter)
                        .onSizeChanged { ownDockHeight = with(density) { it.height.toDp() } }
                        .padding(12.dp),
                )
            }
        }
    }
    SelectionExplanationSheet(viewModel.selection, onOpenTranslationHelp = openTranslationHelp, onSignIn = openAccount)
    SentenceQuestionSheet(viewModel.questions, onOpenTranslationHelp = openTranslationHelp)
}

@Composable
private fun Transcript(state: ReaderUiState, viewModel: ReaderViewModel, coveredBottom: Dp, modifier: Modifier) {
    val text = state.text ?: return
    val model = viewModel.selection.model
    val followAudio: (() -> Unit)? = if (state.hasAudio && state.mode == ReadingMode.TRACK) viewModel::followAudio else null
    if (state.layout == ReaderTextLayout.PAGES) {
        BookPagedTranscript(
            text = text,
            modifier = modifier,
            fontScale = state.settings.fontScale,
            differentiateWithoutColor = state.settings.differentiateWithoutColor,
            vocabulary = state.vocabulary,
            activeCue = state.activeCue,
            audioOffset = state.audioOffset,
            following = state.following && followAudio != null,
            followGeneration = state.followGeneration,
            onFollowingChanged = viewModel::setFollowing,
            onFollowAudio = followAudio,
            initialReadingOffset = state.initialReadingOffset,
            onReadingOffsetChanged = viewModel::onReadingOffsetChanged,
            translations = state.autoTranslation.translations,
            parallelText = state.autoTranslation.mode,
            layoutRevision = state.autoTranslation.layoutRevision,
            revealedEnd = state.revealedEnd,
            onPageVisible = viewModel::onPageVisible,
            allowManualTurn = viewModel::allowManualTurn,
            initialSelection = model.selection?.range,
            selectionClearGeneration = model.clearGeneration,
            onSelectionChange = viewModel::updateSelection,
            onSelectionBegan = viewModel::selectionBegan,
            coveredBottom = coveredBottom,
        )
    } else {
        VerticalTranscript(
            text = text,
            modifier = modifier,
            fontScale = state.settings.fontScale,
            differentiateWithoutColor = state.settings.differentiateWithoutColor,
            vocabulary = state.vocabulary,
            activeCue = state.activeCue,
            audioOffset = state.audioOffset,
            following = state.following && followAudio != null,
            followGeneration = state.followGeneration,
            onFollowingChanged = viewModel::setFollowing,
            onFollowAudio = followAudio,
            initialReadingOffset = state.initialReadingOffset,
            onReadingOffsetChanged = viewModel::onReadingOffsetChanged,
            translatedSentences = state.autoTranslation.translatedSentences,
            initialSelection = model.selection?.range,
            selectionClearGeneration = model.clearGeneration,
            onSelectionChange = viewModel::updateSelection,
            onSelectionBegan = viewModel::selectionBegan,
            coveredBottom = coveredBottom,
        )
    }
}

@Composable
internal fun PlayerBar(
    state: ReaderUiState,
    viewModel: ReaderViewModel,
    requestPlayback: () -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    ReaderPlayerBar(
        modifier = modifier,
        state = state.playback,
        trackTitle = state.activeTrack?.title,
        trackDuration = state.activeTrack?.duration ?: 0.0,
        onToggle = requestPlayback,
        onSkip = viewModel::skip,
        onSeek = viewModel::seek,
        onRate = viewModel::setRate,
        compact = compact,
    )
}

@Composable
private fun VideoSurface(player: Player, modifier: Modifier) {
    AndroidView(
        modifier = modifier.testTag("reader.video"),
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                this.player = player
            }
        },
        update = { view -> view.player = player },
        onRelease = { view -> view.player = null },
    )
}

/** Positions are saved when the screen leaves the foreground; the activity recorder follows the same events. */
@Composable
private fun ReaderLifecycle(viewModel: ReaderViewModel) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onStart()
                Lifecycle.Event.ON_STOP -> viewModel.onStop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            viewModel.onStop()
        }
    }
}

/** `UIApplication.isIdleTimerDisabled` while sound plays: the window stays awake with the shared player flag. */
@Composable
private fun KeepScreenOn() {
    val awake by PlaybackController.keepScreenOn.collectAsStateWithLifecycle()
    val view = LocalView.current
    DisposableEffect(view, awake) {
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = false }
    }
}

/** On API 33+ the playback notification needs `POST_NOTIFICATIONS`; it is asked for once, before the first play. */
@Composable
private fun rememberPlaybackStarter(viewModel: ReaderViewModel): () -> Unit {
    val context = LocalContext.current
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.toggle() }
    return {
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !asked &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            asked = true
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.toggle()
        }
    }
}

private val VIDEO_PORTRAIT_HEIGHT = 200.dp
private val VIDEO_LANDSCAPE_WIDTH = 280.dp
private val SIDE_PLAYER_WIDTH = 300.dp
