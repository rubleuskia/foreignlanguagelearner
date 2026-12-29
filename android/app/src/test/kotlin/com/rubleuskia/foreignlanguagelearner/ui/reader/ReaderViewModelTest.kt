package com.rubleuskia.foreignlanguagelearner.ui.reader

import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.library.WordTimingUpdateService
import com.rubleuskia.foreignlanguagelearner.data.playback.ReadingProgressStore
import com.rubleuskia.foreignlanguagelearner.data.playback.RoomPlaybackPositionStore
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.translation.BookAutoTranslationCoordinator
import com.rubleuskia.foreignlanguagelearner.data.translation.BookTranslationGateways
import com.rubleuskia.foreignlanguagelearner.data.translation.SentenceQuestionGateway
import com.rubleuskia.foreignlanguagelearner.data.translation.UnavailableSentenceQuestionGateway
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyStore
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyIndex
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.book.BookMediaLocator
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.phrase.PhraseAudioPlayer
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSelections
import com.rubleuskia.foreignlanguagelearner.reader.ReaderTextSelection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

/** `ReaderViewModel` on in-memory Room, a temporary library folder and a fake Media3 player. */
@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class ReaderViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private lateinit var paths: LibraryPaths
    private lateinit var vocabulary: ReadingVocabularyStore
    private lateinit var environment: ReaderEnvironment
    private var isOperator = false
    private lateinit var autoTranslation: BookAutoTranslationCoordinator
    private var profileOpen = true
    private var placeWrites = 0
    private val player = ReaderFakePlayer()
    private val listening = mutableListOf<String>()
    private val itemID = UUID.randomUUID()
    private var viewModel: ReaderViewModel? = null
    private val models = mutableListOf<ReaderViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val storage = ProfileStorage(ProfileStorage.Roots(folder.newFolder("files"), folder.newFolder("caches")))
        paths = LibraryPaths(storage, "test")
        vocabulary = ReadingVocabularyStore(database, paths::bookDirectory, VocabularyIndex(null))
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val store = PreferenceDataStoreFactory.create(scope = scope) { folder.newFile("settings.preferences_pb") }
        val settings = DeviceSettings(store)
        val repository = LibraryRepository(database, paths)
        autoTranslation = BookAutoTranslationCoordinator(
            database,
            vocabulary,
            BookTranslationGateways(
                pages = { throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION) },
                sentences = { throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION) },
            ),
            settings,
            { false },
            scope,
        )
        environment = object : ReaderEnvironment {
            override val repository: LibraryRepository = repository
            override val vocabulary: ReadingVocabularyStore get() = this@ReaderViewModelTest.vocabulary
            override val settings: DeviceSettings = settings
            override val readingProgress = ReadingProgressStore {
                placeWrites += 1
                it(database)
            }
            override val autoTranslation: BookAutoTranslationCoordinator
                get() = if (profileOpen) this@ReaderViewModelTest.autoTranslation else error("No profile is open")
            override val questions: SentenceQuestionGateway = UnavailableSentenceQuestionGateway
            override val wordTimings = WordTimingUpdateService(database, paths)
            override val io: CoroutineDispatcher = dispatcher
            override val computation: CoroutineDispatcher = dispatcher

            override suspend fun reportsSync(): Boolean = isOperator

            override fun bookDirectory(itemID: UUID): File = paths.bookDirectory(itemID)
        }
    }

    @After
    fun tearDown() {
        viewModel?.onCleared()
        // The queries of every model end before the main dispatcher goes: Room answers from threads of its own.
        val jobs = models.map { it.viewModelScope.coroutineContext.job }
        jobs.forEach { it.cancel() }
        awaitUntil(dispatcher) { jobs.all { it.isCompleted } }
        settle(dispatcher)
        database.close()
        Dispatchers.resetMain()
    }

    private fun seedBook(lastTrackID: String? = null, lastPosition: Double = 0.0, secondTrackPosition: Double = 0.0) {
        val directory = paths.bookDirectory(itemID).apply { mkdirs() }
        File(directory, "text.txt").writeText("Pierwszy rozdział. Drugi rozdział.")
        File(directory, "01.srt").writeText("1\n00:00:00,000 --> 00:00:05,000\nPierwszy rozdział.\n")
        File(directory, "01.mp3").writeBytes(ByteArray(1))
        File(directory, "02.mp3").writeBytes(ByteArray(1))
        val book = LearningItemEntity(
            id = itemID,
            title = "Book",
            mediaKind = "audio",
            mediaFilename = "",
            transcriptFilename = "text.txt",
            duration = 20.0,
            sourceLanguageCode = "pl",
            tracks = listOf(
                LearningTrack(
                    id = "t1",
                    title = "One",
                    mediaFilename = "01.mp3",
                    subtitleFilename = "01.srt",
                    duration = 10.0,
                    alignmentStatus = TrackAlignmentStatus.ALIGNED,
                ),
                LearningTrack(
                    id = "t2",
                    title = "Two",
                    mediaFilename = "02.mp3",
                    duration = 10.0,
                    lastPosition = secondTrackPosition,
                ),
            ),
            lastTrackID = lastTrackID,
            lastPosition = lastPosition,
        )
        runBlocking {
            database.learningItems().upsert(book)
            vocabulary.start()
        }
    }

    /** Two synchronized chapters of three sentences each, five seconds apart with pauses between them. */
    private fun seedTimedChapters(
        firstPosition: Double = 0.0,
        firstOffset: Int? = null,
        cues: List<String> = listOf("Raz.", "Dwa.", "Trzy."),
    ) {
        val directory = paths.bookDirectory(itemID).apply { mkdirs() }
        File(directory, "text.txt").writeText("Raz. Dwa. Trzy.")
        val subtitles = "1\n00:00:02,000 --> 00:00:04,000\n${cues[0]}\n\n" +
            "2\n00:00:05,000 --> 00:00:07,000\n${cues[1]}\n\n3\n00:00:08,000 --> 00:00:09,000\n${cues[2]}\n"
        val tracks = listOf("t1", "t2").map {
            File(directory, "$it.srt").writeText(subtitles)
            File(directory, "$it.mp3").writeBytes(ByteArray(1))
            LearningTrack(
                id = it,
                title = it,
                mediaFilename = "$it.mp3",
                subtitleFilename = "$it.srt",
                duration = 10.0,
                alignmentStatus = TrackAlignmentStatus.ALIGNED,
                lastPosition = if (it == "t1") firstPosition else 0.0,
                readingCharacterOffset = firstOffset.takeIf { _ -> it == "t1" },
            )
        }
        runBlocking {
            database.learningItems().upsert(
                LearningItemEntity(
                    id = itemID,
                    title = "Book",
                    mediaKind = "audio",
                    mediaFilename = "",
                    transcriptFilename = "text.txt",
                    duration = 20.0,
                    sourceLanguageCode = "pl",
                    tracks = tracks,
                    lastTrackID = "t1",
                    lastPosition = firstPosition,
                ),
            )
            vocabulary.start()
        }
    }

    private fun savedOffset(trackID: String): Int? =
        runBlocking { database.learningItems().get(itemID) }!!.tracks.first { it.id == trackID }.readingCharacterOffset

    private fun seedTextOnly() {
        val directory = paths.bookDirectory(itemID).apply { mkdirs() }
        File(directory, "text.txt").writeText("Tylko tekst.")
        runBlocking {
            database.learningItems().upsert(
                LearningItemEntity(
                    id = itemID,
                    title = "Text",
                    mediaKind = "text",
                    mediaFilename = "",
                    transcriptFilename = "text.txt",
                    duration = 0.0,
                    segments = listOf(TranscriptSegment(text = "Tylko tekst.")),
                    readingCharacterOffset = 3,
                ),
            )
        }
    }

    private fun open(): ReaderViewModel {
        val players = object : ReaderPlayers {
            override fun bookController(mediaLocator: BookMediaLocator): BookPlaybackController {
                val scope = CoroutineScope(SupervisorJob() + dispatcher)
                val controller = PlaybackController(player, ImmediateAudioSession(), scope)
                return BookPlaybackController(
                    controller,
                    mediaLocator,
                    RoomPlaybackPositionStore { it(database) },
                    CoroutineScope(SupervisorJob() + dispatcher),
                )
            }

            // The dock asks for it as soon as the selected phrase has audio, also in tests that never play a phrase.
            override fun phrasePlayer(): PhraseAudioPlayer {
                val scope = CoroutineScope(SupervisorJob() + dispatcher)
                return PhraseAudioPlayer(PlaybackController(ReaderFakePlayer(), ImmediateAudioSession(), scope))
            }
        }
        val model = ReaderViewModel(
            handle = SavedStateHandle(mapOf("itemID" to itemID.toString())),
            environment = environment,
            players = players,
            mediaLocator = BookMediaLocator { id, filename -> Uri.fromFile(File(paths.bookDirectory(id), filename)) },
            dictionary = NoDictionary(),
            activity = object : ReaderActivityTracking {
                override fun startReading(itemID: UUID) {
                    listening += "reading"
                }

                override fun startListening(itemID: UUID) {
                    listening += "listening"
                }

                override fun stop() {
                    listening += "stop"
                }
            },
        )
        viewModel = model
        models += model
        settle(dispatcher)
        player.finishSeek()
        settle(dispatcher)
        return model
    }

    /** PAR-09: a refused archive leaves the chapter on the screen and says why. */
    @Test
    fun aRefusedPhraseAudioUpdateReportsTheReasonAndKeepsTheChapter() {
        seedBook()
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        val text = model.state.value.text
        val file = folder.newFile("not-a-book.zip").apply { writeText("plain text") }
        model.updateWordTimings(ImportSource.of(file))
        assertTrue(model.state.value.updatingWordTimings || model.state.value.message == null)
        awaitUntil(dispatcher) { model.state.value.message != null }
        assertEquals(LocalizableMessage("The file is not a ZIP archive."), model.state.value.message?.failure)
        assertFalse(model.state.value.updatingWordTimings)
        assertEquals(text, model.state.value.text)
    }

    @Test
    fun parallelTextSaysWhyItWaitsWhenTheReadingVocabularyCouldNotLoad() {
        // A completed chapter whose subtitles are gone: loading the vocabulary fails and the store never gets ready.
        val directory = paths.bookDirectory(itemID).apply { mkdirs() }
        File(directory, "text.txt").writeText("Pierwszy rozdział.")
        File(directory, "01.mp3").writeBytes(ByteArray(1))
        runBlocking {
            database.learningItems().upsert(
                LearningItemEntity(
                    id = itemID,
                    title = "Book",
                    mediaKind = "audio",
                    mediaFilename = "",
                    transcriptFilename = "text.txt",
                    duration = 10.0,
                    sourceLanguageCode = "pl",
                    tracks = listOf(
                        LearningTrack(
                            id = "t1",
                            title = "One",
                            mediaFilename = "01.mp3",
                            subtitleFilename = "missing.srt",
                            duration = 10.0,
                            isCompleted = true,
                        ),
                    ),
                ),
            )
            vocabulary.start()
        }
        assertFalse(vocabulary.ready)
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        model.setParallelTextMode(ParallelTextMode.TAP)
        awaitUntil(dispatcher) { model.state.value.autoTranslation.enabled }
        val auto = model.state.value.autoTranslation
        assertTrue(auto.waitingForVocabulary)
        assertTrue(
            auto.errorMessage.toString(),
            auto.errorMessage.toString().startsWith("Could not update reading vocabulary"),
        )
    }

    @Test
    fun openingRestoresTheLastTrackAndItsPositionAndLoadsTheText() {
        seedBook(lastTrackID = "t2", lastPosition = 15.0, secondTrackPosition = 5.0)
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        val state = model.state.value
        assertEquals("t2", state.playback.activeTrackID)
        assertEquals(5.0, state.playback.localPosition, 0.0)
        assertEquals(15.0, state.playback.globalPosition, 0.0)
        assertTrue(player.currentUri!!.endsWith("/02.mp3"))
        // The second track has no subtitles: the full text is shown without an active cue.
        assertEquals(ReadingMode.FULL, state.mode)
        assertEquals("Pierwszy rozdział. Drugi rozdział.", state.text?.text)
        assertFalse(state.text!!.timed)
        assertEquals("Two", state.activeTrack?.title)
    }

    @Test
    fun theEndOfATrackMarksItReadAndAdvancesToTheNextOne() {
        seedBook()
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null && model.state.value.mode == ReadingMode.TRACK }
        assertEquals("t1", model.state.value.playback.activeTrackID)
        assertTrue(model.state.value.text!!.timed)

        model.toggle()
        settle(dispatcher)
        awaitUntil(dispatcher) { model.state.value.playback.wantsToPlay }
        player.advance(10.0)
        player.end()
        settle(dispatcher)

        awaitUntil(dispatcher) {
            runBlocking { database.learningItems().get(itemID) }?.tracks?.first { it.id == "t1" }?.isCompleted == true
        }
        awaitUntil(dispatcher) { model.state.value.playback.activeTrackID == "t2" }
        assertTrue(model.state.value.playback.wantsToPlay)
        awaitUntil(dispatcher) { vocabulary.forms("pl").isNotEmpty() }
        // "Continue" opens the chapter now playing: the completion must not overwrite the position saved meanwhile.
        awaitUntil(dispatcher) {
            val saved = runBlocking { database.learningItems().get(itemID) }
            saved?.lastTrackID == "t2" && saved.tracks.first { it.id == "t1" }.isCompleted
        }
        assertEquals(setOf("pierwszy", "rozdział"), vocabulary.forms("pl"))
        assertTrue(listening.contains("listening"))
    }

    /** R5-PAR-06: "Time with the book" counts the audio that goes on with the screen off. */
    @Test
    fun theTimeOfTheAudioGoesOnWhenTheScreenIsLeft() {
        seedBook()
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        assertEquals("Nothing is counted before the screen is shown", emptyList<String>(), listening)
        model.onStart()
        assertEquals("reading", listening.last())
        model.toggle()
        settle(dispatcher)
        awaitUntil(dispatcher) { listening.last() == "listening" }
        model.onStop()
        assertEquals("listening", listening.last())
        assertFalse("stop" in listening)
        model.onStart()
        assertEquals("listening", listening.last())

        model.onStop()
        model.toggle()
        settle(dispatcher)
        awaitUntil(dispatcher) { listening.last() == "stop" }
        model.onStart()
        assertEquals("reading", listening.last())
        model.onStop()
        assertEquals("stop", listening.last())
    }

    @Test
    fun onlyAnOperatorIsOfferedTheSyncReport() {
        seedBook()
        val learner = open()
        awaitUntil(dispatcher) { learner.state.value.text != null }
        assertFalse(learner.state.value.reportsSync)
        learner.onCleared()
        isOperator = true
        val operator = open()
        awaitUntil(dispatcher) { operator.state.value.reportsSync }
    }

    @Test
    fun reportingASyncIssueCapturesTheMomentAndPausesTheAudio() {
        seedBook()
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null && model.state.value.mode == ReadingMode.TRACK }
        model.toggle()
        settle(dispatcher)
        awaitUntil(dispatcher) { model.state.value.playback.wantsToPlay }
        // The play opened the track with a seek of its own; it must land before the listener scrubs, or the
        // scrub supersedes it and the open counts as failed.
        player.finishSeek()
        settle(dispatcher)
        // The listener scrubbed to four seconds; the controller records the target before the player settles.
        model.seek(4.0)
        settle(dispatcher)
        player.finishSeek()
        settle(dispatcher)
        awaitUntil(dispatcher) { model.state.value.playback.localPosition == 4.0 }

        model.reportSyncIssue()
        settle(dispatcher)
        val moment = model.state.value.syncReport!!
        assertEquals("t1", moment.track.id)
        assertEquals("Book", moment.source.title)
        assertEquals(listOf("t1", "t2"), moment.source.tracks.map { it.id })
        assertEquals(4.0, moment.playback.position, 0.0)
        assertTrue(moment.playback.playing)
        assertEquals("track", moment.playback.mode)
        assertEquals("Pierwszy rozdział.", moment.document.segments.single().text)
        assertFalse(model.state.value.playback.wantsToPlay)

        model.syncReportSent()
        model.closeSyncReport()
        settle(dispatcher)
        assertEquals(R.string.thank_you_the_sync_report_was_sent_for_review, model.state.value.message?.resource)
        assertEquals(null, model.state.value.syncReport)
    }

    @Test
    fun leavingTheScreenSavesTheReadingOffsetAndThePlaybackPosition() {
        seedBook(lastTrackID = "t2")
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        player.advance(4.0)
        settle(dispatcher)
        model.onReadingOffsetChanged(42)
        model.onStop()
        awaitUntil(dispatcher) {
            val saved = runBlocking { database.learningItems().get(itemID) }
            saved?.readingCharacterOffset == 42 && saved.lastTrackID == "t2" && saved.lastPosition > 0
        }
        assertEquals("stop", listening.last())
    }

    /** Signing out with a book open closes the profile first; the reader still closes the coordinator it opened. */
    @Test
    fun closingAfterTheProfileIsGoneClosesTheCoordinatorOfTheOpenedBook() {
        seedTextOnly()
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        model.setParallelTextMode(ParallelTextMode.UNDER)
        awaitUntil(dispatcher) { autoTranslation.state.value.mode == ParallelTextMode.UNDER }
        profileOpen = false
        model.onCleared()
        settle(dispatcher)
        assertEquals(ParallelTextMode.OFF, autoTranslation.state.value.mode)
    }

    @Test
    fun parallelTextSettingsPersistThroughTheViewModel() {
        seedTextOnly()
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        assertEquals(ParallelTextMode.OFF, model.state.value.autoTranslation.mode)
        model.setParallelTextMode(ParallelTextMode.UNDER)
        awaitUntil(dispatcher) { model.state.value.autoTranslation.mode == ParallelTextMode.UNDER }
        assertTrue(model.state.value.autoTranslation.enabled)
        // The DataStore runs on the test dispatcher: read it from a coroutine, not with `runBlocking`.
        var stored: ParallelTextMode? = null
        CoroutineScope(dispatcher).launch { stored = environment.settings.parallelTextMode(itemID).first() }
        awaitUntil(dispatcher) { stored != null }
        assertEquals(ParallelTextMode.UNDER, stored)
        model.setOnlyNewWords(false)
        model.setAudioFirst(false)
        model.setPrefetch(true)
        awaitUntil(dispatcher) {
            val reader = model.state.value.settings
            !reader.parallelTextOnlyNewWords && !reader.parallelTextAudioFirst && reader.parallelTextPrefetch
        }
        // Untimed text: "Audio first" never hides anything.
        assertEquals(null, model.state.value.revealedEnd)
    }

    @Test
    fun aSelectionCarriesItsSentenceEvenWithoutATranslation() {
        seedTextOnly()
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        model.updateSelection(ReaderTextSelection("tekst", Utf16Range(6, 5), null, null))
        settle(dispatcher)
        val sentence = model.selection.model.selection?.sentence
        assertEquals("Tylko tekst.", sentence?.text)
        assertEquals(Utf16Range(0, 12), sentence?.range)
        assertEquals(null, sentence?.translation)
    }

    /** LIVE-01: "Ask" showed the blank line between two cues in the middle of the sentence. */
    @Test
    fun aQuestionIsAboutTheWholeSentenceOfSeveralCuesWithoutTheirLineBreaks() {
        seedTimedChapters(
            cues = listOf("Raz. Mam niebagatelne\nusprawiedliwienie: przyjaciel na", "świecie. Mam", "drugie."),
        )
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        val text = model.state.value.text!!
        val phrase = Utf16Range.of(text.text, "na  świecie")!!
        model.updateSelection(ReaderSelections.selection(text, phrase, "pl"))
        // The clip is looked up on a thread of its own, and only then the dock asks for the phrase player.
        awaitUntil(dispatcher) { model.selection.dock.value.audio != null }
        settle(dispatcher)
        val selection = model.selection.model.selection!!
        val sentence = "Mam niebagatelne usprawiedliwienie: przyjaciel na świecie."
        assertEquals(sentence, selection.sentence?.text)
        assertEquals("Raz. $sentence Mam drugie.", selection.sentence?.context?.text)
        model.questions.open(selection)
        val question = model.questions.state.value!!
        assertEquals("na świecie", question.selectedText)
        assertEquals(sentence, question.sentence.text)
        assertEquals(sentence, question.preview.selectedText)
        // The clip is both cues, not the one the phrase begins in.
        assertEquals(2.0..7.0, question.preview.audioRange)
        assertEquals(2.0..7.0, question.preview.phraseAudioRange)
    }

    @Test
    fun aTextOnlyBookOpensWithoutAPlayerAndRestoresTheOffset() {
        seedTextOnly()
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        val state = model.state.value
        assertFalse(state.hasAudio)
        assertEquals(3, state.initialReadingOffset)
        assertEquals("Tylko tekst.", state.text?.text)
        assertEquals(null, state.playback.activeTrackID)
    }

    /** R4-PAR-02: the profile closes right after its screens are cleared and waits only for the writes that reached it. */
    @Test
    fun aClearedReaderHandsItsPlaceOverAtOnce() {
        seedTextOnly()
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        model.onReadingOffsetChanged(5)
        assertEquals(0, placeWrites)

        model.onCleared()

        assertEquals(1, placeWrites)
        awaitUntil(dispatcher) { runBlocking { database.learningItems().get(itemID) }?.readingCharacterOffset == 5 }
    }

    /** The audio stands in a pause after the second sentence: the chapter opens there and follows. */
    @Test
    fun aChapterTheReaderDidNotLeaveOpensAtItsAudio() {
        seedTimedChapters(firstPosition = 7.5)
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        val state = model.state.value
        assertTrue(state.following)
        assertEquals(null, state.activeCue)
        assertEquals(state.text!!.cues[1].location, state.audioOffset)
        assertEquals(state.text!!.cues[1].location, state.initialReadingOffset)
    }

    @Test
    fun thePlaceTheReaderWentToIsSavedOnTheChapterAndOpensAgain() {
        seedTimedChapters(firstPosition = 7.5)
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        val place = model.state.value.text!!.cues[2].location
        // The audio's own page is not a place the reader chose.
        model.onReadingOffsetChanged(model.state.value.audioOffset!!)
        model.onStop()
        settle(dispatcher)
        assertEquals(null, savedOffset("t1"))
        model.setFollowing(false)
        model.onReadingOffsetChanged(place)
        // A rotation or the other layout builds the transcript again at the same place.
        awaitUntil(dispatcher) { model.state.value.initialReadingOffset == place }
        model.onStop()
        awaitUntil(dispatcher) { savedOffset("t1") == place }
        assertEquals(0, runBlocking { database.learningItems().get(itemID) }!!.readingCharacterOffset)

        model.onCleared()
        val reopened = open()
        awaitUntil(dispatcher) { reopened.state.value.text != null }
        assertFalse(reopened.state.value.following)
        assertEquals(place, reopened.state.value.initialReadingOffset)
        assertEquals(7.5, reopened.state.value.playback.localPosition, 0.0)
    }

    /**
     * On the device the controller's new chapter reaches the view model inside `open`, before it has shown the
     * restored chapter: the real main dispatcher runs the collector at once, the one of the other tests queues it.
     */
    @Test
    fun openingTheBookDoesNotForgetTheSavedPlace() {
        Dispatchers.resetMain()
        seedTimedChapters(firstPosition = 7.5, firstOffset = 10)
        repeat(2) {
            val model = open()
            awaitUntil(dispatcher) { model.state.value.text != null }
            assertEquals(10, model.state.value.initialReadingOffset)
            assertFalse(model.state.value.following)
            model.onStop()
            settle(dispatcher)
            assertEquals(10, savedOffset("t1"))
            model.onCleared()
            settle(dispatcher)
        }
    }

    @Test
    fun followingTheAudioAgainForgetsThePlace() {
        seedTimedChapters(firstPosition = 7.5, firstOffset = 1)
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        assertFalse(model.state.value.following)
        assertEquals(1, model.state.value.initialReadingOffset)
        model.followAudio()
        awaitUntil(dispatcher) { savedOffset("t1") == null }
        awaitUntil(dispatcher) { model.state.value.following }
        assertEquals(model.state.value.audioOffset, model.state.value.initialReadingOffset)
    }

    /** R2-AND2-03: the current chapter chosen again starts over, its text and its audio. */
    @Test
    fun choosingTheOpenChapterAgainStartsItsTextAndAudioOver() {
        seedTimedChapters(firstPosition = 7.5, firstOffset = 10)
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        val generation = model.state.value.chapterGeneration
        model.updateSelection(ReaderTextSelection("Dwa", Utf16Range(6, 3), null, null))
        model.selectTrack("t1")
        awaitUntil(dispatcher) { model.state.value.chapterGeneration == generation + 1 }
        player.finishSeek()
        settle(dispatcher)
        val state = model.state.value
        assertEquals(0.0, state.playback.localPosition, 0.0)
        assertTrue(state.following)
        assertEquals(0, state.initialReadingOffset)
        assertEquals(0, state.audioOffset)
        assertEquals(null, model.selection.model.selection)
        awaitUntil(dispatcher) { savedOffset("t1") == null }
    }

    @Test
    fun choosingAnotherChapterStartsItFromItsBeginning() {
        seedTimedChapters(firstPosition = 7.5)
        val model = open()
        awaitUntil(dispatcher) { model.state.value.text != null }
        model.setFollowing(false)
        model.onReadingOffsetChanged(12)
        model.selectTrack("t2")
        awaitUntil(dispatcher) { model.state.value.text != null && model.state.value.playback.activeTrackID == "t2" }
        assertTrue(model.state.value.following)
        assertEquals(0, model.state.value.initialReadingOffset)
        awaitUntil(dispatcher) { savedOffset("t1") == 12 }
        assertEquals(null, savedOffset("t2"))
    }
}
