package com.rubleuskia.foreignlanguagelearner.ui.importing

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.core.library.BookSynchronizationState
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.importing.BookCoverService
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportDecision
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceAction
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyStatistics
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject

/** What the user has (`BookImportView.Source`); the raw values are the iOS accessibility ids `import.source.<id>`. */
enum class ImportSourceKind(val id: String) { TEXT("text"), AUDIO("audio"), TRACKS("tracks"), PACKAGE("package") }

enum class WizardStep { CHOOSE, CHECKING, REVIEW, COMMITTING, DONE }

/** The cover chosen on the review step: a bundled name, the archive's own cover, or an uploaded image. */
sealed class CoverChoice {
    data class Bundled(val name: String) : CoverChoice()
    data object Archive : CoverChoice()
    data class Custom(val data: ByteArray) : CoverChoice()
}

data class ImportWizardUiState(
    val step: WizardStep = WizardStep.CHOOSE,
    val update: LearningItemEntity? = null,
    val action: BookResourceAction? = null,
    val kind: ImportSourceKind = ImportSourceKind.TEXT,
    val audioZip: Boolean = false,
    val text: ImportSource? = null,
    val audio: ImportSource? = null,
    val archive: ImportSource? = null,
    val preview: BookImportService.Preview? = null,
    val title: String = "",
    val language: String = "pl",
    val orderedTracks: List<BookImportService.PreviewTrack> = emptyList(),
    val transcriptPath: String? = null,
    val externalTranscript: ImportSource? = null,
    val cover: CoverChoice = CoverChoice.Bundled(BookCoverService.bundled.first()),
    val statistics: VocabularyStatistics? = null,
    val reviewedFingerprint: String? = null,
    val vocabularyError: String? = null,
    val error: String? = null,
    val result: LearningItemEntity? = null,
    val alreadyImported: Boolean = false,
    /** Set when the account has no place for a new own book; the screen shows the limits. */
    val limit: LibraryLimit? = null,
) {
    val isUpdate: Boolean get() = update != null

    /** The sources this wizard offers: a resource update narrows them to the resource being replaced. */
    val kinds: List<ImportSourceKind>
        get() = when (action) {
            null -> ImportSourceKind.entries
            BookResourceAction.TEXT -> listOf(ImportSourceKind.TEXT)
            BookResourceAction.AUDIO -> listOf(ImportSourceKind.AUDIO, ImportSourceKind.TRACKS)
            BookResourceAction.SYNCHRONIZATION -> listOf(ImportSourceKind.PACKAGE)
        }

    val canCheck: Boolean
        get() = when (kind) {
            ImportSourceKind.TEXT -> text != null
            ImportSourceKind.AUDIO -> if (audioZip) archive != null else audio != null
            ImportSourceKind.TRACKS, ImportSourceKind.PACKAGE -> archive != null
        }

    val hasText: Boolean get() = transcriptPath != null || externalTranscript != null

    /**
     * Whether the review step offers the Move up / Move down arrows: a manifest package carries text mappings in
     * its track order, so it is shown as it is (`.moveDisabled(value.isManifestPackage)` on iOS).
     */
    val canReorderTracks: Boolean get() = preview?.isManifestPackage == false && orderedTracks.size > 1

    /** Whether saving replaces files the book already has, which the wizard confirms first (`replacing` on iOS). */
    val replacing: Boolean
        get() = when (action) {
            null -> false
            BookResourceAction.TEXT -> update?.hasText == true
            BookResourceAction.AUDIO -> update?.hasAudio == true
            BookResourceAction.SYNCHRONIZATION -> update?.tracks?.any { it.subtitleFilename != null } == true
        }

    val synchronization: BookSynchronizationState?
        get() = preview?.tracks?.takeIf { it.isNotEmpty() }?.let { tracks ->
            BookSynchronizationState.resolve(
                tracks.map {
                    com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack(
                        id = it.id,
                        title = it.title,
                        mediaFilename = it.mediaFilename,
                        subtitleFilename = it.subtitleFilename,
                        duration = it.duration,
                        alignmentStatus = it.alignmentStatus,
                    )
                },
            )
        }

    val canCommit: Boolean
        get() = preview != null && title.isNotBlank() && error == null &&
            (!hasText || reviewedFingerprint != null) && (orderedTracks.isNotEmpty() || hasText)

    /**
     * The state after moving the track at [index] by [offset] rows. A manifest package and an impossible move leave
     * the state as it is; a changed order clears an earlier commit error, so the book can be saved again.
     */
    fun movingTrack(index: Int, offset: Int): ImportWizardUiState {
        val target = index + offset
        if (!canReorderTracks || index !in orderedTracks.indices || target !in orderedTracks.indices) return this
        val tracks = orderedTracks.toMutableList()
        tracks.add(target, tracks.removeAt(index))
        return copy(orderedTracks = tracks, error = null)
    }
}

/** The two-step book wizard (`BookImportView`): choose files, review, commit through [LibraryBookImporter]. */
@HiltViewModel
@Suppress("TooManyFunctions")
class ImportWizardViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val services: ProfileServices,
    private val gate: PersonalBookGate,
) : ViewModel() {
    private val route = handle.toRoute<Route.ImportWizard>()
    private val local = MutableStateFlow(ImportWizardUiState())
    val state: StateFlow<ImportWizardUiState> = local
    private var vocabularyJob: Job? = null

    /** Names this new book to the account backend; kept for the whole wizard so a retry does not use another place. */
    private val claimId = UUID.randomUUID()

    init {
        viewModelScope.launch {
            val itemID = route.itemID?.let(UUID::fromString)
            val action = BookResourceAction.fromRaw(route.action)
            val item = itemID?.let { services.entry.libraryRepository().item(it) }
            local.update { current ->
                val kinds = current.copy(update = item, action = action).kinds
                current.copy(update = item, action = action, kind = kinds.first(), title = item?.title.orEmpty())
            }
            if (item == null) {
                val obstacle = gate.obstacle()
                local.update { it.copy(limit = obstacle) }
            }
            UiTestFixtures.coverImportExample()?.takeIf { ImportSourceKind.TEXT in local.value.kinds }?.let { example ->
                local.update { it.copy(kind = ImportSourceKind.TEXT, text = example) }
                check()
            }
        }
    }

    fun setKind(kind: ImportSourceKind) = local.update { it.copy(kind = kind) }

    fun setAudioZip(value: Boolean) = local.update { it.copy(audioZip = value) }

    fun pickText(resolver: ContentResolver, uri: Uri) = local.update { it.copy(text = ImportSource.of(resolver, uri)) }

    fun pickAudio(resolver: ContentResolver, uri: Uri) = local.update {
        it.copy(
            audio = ImportSource.of(resolver, uri),
        )
    }

    fun pickArchive(resolver: ContentResolver, uri: Uri) = local.update {
        it.copy(
            archive = ImportSource.of(resolver, uri),
        )
    }

    /** "Check files": stages the chosen files and opens the review step; a preview left by "Back" is dropped first. */
    fun check() {
        val current = local.value
        if (!current.canCheck || current.step == WizardStep.CHECKING) return
        val service = services.entry.bookImport()
        viewModelScope.launch {
            local.update { it.copy(step = WizardStep.CHECKING, error = null, preview = null) }
            try {
                current.preview?.let { service.cancel(it) }
                val preview = when (current.kind) {
                    ImportSourceKind.TEXT -> service.previewFiles(null, current.text)
                    ImportSourceKind.AUDIO -> if (current.audioZip) {
                        service.previewArchive(current.archive!!)
                    } else {
                        service.previewFiles(current.audio, current.text)
                    }
                    ImportSourceKind.TRACKS, ImportSourceKind.PACKAGE -> service.previewArchive(current.archive!!)
                }
                val external = current.text?.takeIf {
                    current.kind != ImportSourceKind.TEXT && !(current.kind == ImportSourceKind.AUDIO && !current.audioZip)
                }
                review(preview, external)
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(step = WizardStep.CHOOSE, error = error.message ?: error.toString()) }
            }
        }
    }

    private fun review(preview: BookImportService.Preview, external: ImportSource?) {
        local.update { current ->
            val update = current.update
            current.copy(
                step = WizardStep.REVIEW,
                preview = preview,
                title = update?.title ?: preview.title,
                language = update?.sourceLanguageCode ?: SourceLanguage.canonical(preview.sourceLanguage),
                orderedTracks = preview.tracks,
                transcriptPath = if (external == null) preview.selectedTranscript else null,
                externalTranscript = external,
                cover = if (preview.coverFilename != null) CoverChoice.Archive else current.cover,
                statistics = null,
                reviewedFingerprint = null,
            )
        }
        refreshVocabulary()
    }

    /** "Back" on the review step: returns to the chosen files; the staged preview is replaced by the next check. */
    fun back() {
        if (local.value.step != WizardStep.REVIEW) return
        vocabularyJob?.cancel()
        local.update { it.copy(step = WizardStep.CHOOSE, error = null) }
    }

    fun setTitle(value: String) = local.update { it.copy(title = value) }

    fun setLanguage(code: String) {
        local.update { it.copy(language = code) }
        refreshVocabulary()
    }

    fun setTranscript(path: String?) {
        local.update { it.copy(transcriptPath = path, externalTranscript = null) }
        refreshVocabulary()
    }

    fun pickExternalTranscript(resolver: ContentResolver, uri: Uri) {
        local.update { it.copy(externalTranscript = ImportSource.of(resolver, uri), transcriptPath = null) }
        refreshVocabulary()
    }

    fun moveTrack(index: Int, offset: Int) = local.update { it.movingTrack(index, offset) }

    fun setCover(choice: CoverChoice) = local.update { it.copy(cover = choice) }

    fun pickCover(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            try {
                val data = withContext(Dispatchers.IO) { BookCoverService.load(ImportSource.of(resolver, uri)) }
                local.update { it.copy(cover = CoverChoice.Custom(data)) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(error = error.message ?: error.toString()) }
            }
        }
    }

    fun dismissLimit() = local.update { it.copy(limit = null) }

    fun clearError() = local.update { it.copy(error = null) }

    /** Where the preview staged the book folder, for the archive's own cover. */
    fun stagedBook(preview: BookImportService.Preview): File =
        File(services.entry.libraryPaths().staging(preview.id), BookImportService.BOOK_DIRECTORY)

    /** "Effect on this book": the words of the chosen text against the studied vocabulary. */
    private fun refreshVocabulary() {
        vocabularyJob?.cancel()
        val current = local.value
        val preview = current.preview ?: return
        if (!current.hasText) {
            local.update { it.copy(statistics = null, reviewedFingerprint = null, vocabularyError = null) }
            return
        }
        vocabularyJob = viewModelScope.launch {
            try {
                val words = services.entry.importer().wizardPreview(preview, current.transcriptPath, current.externalTranscript)
                val statistics = services.entry.vocabulary().statistics(words.words, current.language)
                local.update { it.copy(statistics = statistics, reviewedFingerprint = words.fingerprint, vocabularyError = null) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(statistics = null, reviewedFingerprint = null, vocabularyError = error.message) }
            }
        }
    }

    fun commit() {
        val current = local.value
        val preview = current.preview ?: return
        if (!current.canCommit || current.step == WizardStep.COMMITTING) return
        val decision = ImportDecision(
            preview = preview,
            title = current.title,
            language = current.language,
            orderedTracks = current.orderedTracks,
            transcriptPath = current.transcriptPath,
            externalTranscript = current.externalTranscript,
            coverSelection = when (val cover = current.cover) {
                is CoverChoice.Bundled -> cover.name
                CoverChoice.Archive -> "archive"
                is CoverChoice.Custom -> "custom"
            },
            coverData = (current.cover as? CoverChoice.Custom)?.data,
            reviewedFingerprint = current.reviewedFingerprint,
        )
        viewModelScope.launch {
            local.update { it.copy(step = WizardStep.COMMITTING, error = null) }
            try {
                val importer = services.entry.importer()
                val update = current.update
                val action = current.action
                val (item, already) = if (update != null && action != null) {
                    importer.commitUpdate(decision, update.id, action, update.resourceRevision, current.hasText) to false
                } else {
                    gate.claim(claimId)
                    val outcome = importer.commitNew(decision, current.hasText)
                    outcome.item to outcome.alreadyImported
                }
                local.update { it.copy(step = WizardStep.DONE, result = item, alreadyImported = already) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: LibraryLimitException) {
                local.update { it.copy(step = WizardStep.REVIEW, limit = error.limit) }
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(step = WizardStep.REVIEW, error = error.message ?: error.toString()) }
            }
        }
    }

    /** Leaving the wizard before the commit drops the staged files. */
    fun cancel() {
        val preview = local.value.preview ?: return
        if (local.value.step == WizardStep.DONE) return
        viewModelScope.launch { runCatching { services.entry.bookImport().cancel(preview) } }
    }

    override fun onCleared() {
        val preview = local.value.preview
        if (preview != null && local.value.step != WizardStep.DONE) {
            val service = services.entry.bookImport()
            CoroutineScope(Dispatchers.IO).launch { runCatching { service.cancel(preview) } }
        }
    }
}
