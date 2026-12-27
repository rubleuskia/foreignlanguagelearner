package com.rubleuskia.foreignlanguagelearner.ui.importing

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.library.BookSynchronizationState
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.importing.BookCoverService
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportDecision
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceAction
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyStatistics
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/**
 * What the user has (`BookImportView.Source`); the raw values are the iOS accessibility ids `import.source.<id>`.
 * A new book starts from [TEXT] or [AUDIO]; a [PACKAGE] only adds synchronization to a book already in the library.
 */
enum class ImportSourceKind(val id: String) { TEXT("text"), AUDIO("audio"), PACKAGE("package") }

enum class WizardStep { CHOOSE, CHECKING, REVIEW, COMMITTING, DONE }

/** The cover chosen on the review step: a bundled name or an uploaded image. */
sealed class CoverChoice {
    data class Bundled(val name: String) : CoverChoice()
    data class Custom(val data: ByteArray) : CoverChoice()
}

data class ImportWizardUiState(
    val step: WizardStep = WizardStep.CHOOSE,
    val update: LearningItemEntity? = null,
    val action: BookResourceAction? = null,
    val kind: ImportSourceKind = ImportSourceKind.TEXT,
    val text: ImportSource? = null,
    val audio: ImportSource? = null,
    val archive: ImportSource? = null,
    val preview: BookImportService.Preview? = null,
    val title: String = "",
    /** The title the last check took from the file; it follows another file until the user types a title. */
    val suggestedTitle: String = "",
    val language: String = ProfileSettings.DEFAULT_NEW_BOOK_LANGUAGE,
    val cover: CoverChoice = CoverChoice.Bundled(BookCoverService.bundled.first()),
    val statistics: VocabularyStatistics? = null,
    val reviewedFingerprint: String? = null,
    val vocabularyError: LocalizableMessage? = null,
    val error: LocalizableMessage? = null,
    val result: LearningItemEntity? = null,
    val alreadyImported: Boolean = false,
    /** Set when the account has no place for a new own book; the screen shows the limits. */
    val limit: LibraryLimit? = null,
) {
    val isUpdate: Boolean get() = update != null

    /** The sources this wizard offers: a resource update narrows them to the resource being replaced. */
    val kinds: List<ImportSourceKind>
        get() = when (action) {
            null -> listOf(ImportSourceKind.TEXT, ImportSourceKind.AUDIO)
            BookResourceAction.TEXT -> listOf(ImportSourceKind.TEXT)
            BookResourceAction.AUDIO -> listOf(ImportSourceKind.AUDIO)
            BookResourceAction.SYNCHRONIZATION -> listOf(ImportSourceKind.PACKAGE)
        }

    val canCheck: Boolean
        get() = when (kind) {
            ImportSourceKind.TEXT -> text != null
            ImportSourceKind.AUDIO -> audio != null
            ImportSourceKind.PACKAGE -> archive != null
        }

    val tracks: List<BookImportService.PreviewTrack> get() = preview?.tracks.orEmpty()

    val hasText: Boolean get() = preview?.selectedTranscript != null

    /** Whether saving replaces files the book already has, which the wizard confirms first (`replacing` on iOS). */
    val replacing: Boolean
        get() = when (action) {
            null -> false
            BookResourceAction.TEXT -> update?.hasText == true
            BookResourceAction.AUDIO -> update?.hasAudio == true
            BookResourceAction.SYNCHRONIZATION -> update?.tracks?.any { it.subtitleFilename != null } == true
        }

    /** Adding the first text or audio changes nothing else; synchronization always sets conditions for the files. */
    val warnsAboutBook: Boolean get() = replacing || action == BookResourceAction.SYNCHRONIZATION

    val synchronization: BookSynchronizationState?
        get() = tracks.takeIf { it.isNotEmpty() }?.let { tracks ->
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

    /** An earlier failure does not close the way: saving again repeats it with the same checked files. */
    val canCommit: Boolean
        get() = title.isNotBlank() && (!hasText || reviewedFingerprint != null) && (tracks.isNotEmpty() || hasText)

    /** Another source starts without the files, the title and the failure of the previous one. */
    fun choosing(kind: ImportSourceKind): ImportWizardUiState =
        if (kind == this.kind) {
            this
        } else {
            copy(
                kind = kind,
                text = null,
                audio = null,
                archive = null,
                title = update?.title.orEmpty(),
                suggestedTitle = "",
                error = null,
            )
        }

    /** The review step of [preview]: the title, the language and the cover chosen before "Check files again" stay. */
    fun reviewing(preview: BookImportService.Preview): ImportWizardUiState = copy(
        step = WizardStep.REVIEW,
        preview = preview,
        title = if (!isUpdate && (title.isBlank() || title == suggestedTitle)) preview.title else title,
        suggestedTitle = preview.title,
        statistics = null,
        reviewedFingerprint = null,
        vocabularyError = null,
    )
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

    /** Why an own book cannot be added now, as the gate last said; asked again when the limits page closes. */
    private var obstacle: LibraryLimit? = null

    /** Names this new book to the account backend; kept for the whole wizard so a retry does not use another place. */
    private val claimId = UUID.randomUUID()

    init {
        viewModelScope.launch {
            val itemID = route.itemID?.let(UUID::fromString)
            val action = BookResourceAction.fromRaw(route.action)
            val item = itemID?.let { services.entry.libraryRepository().item(it) }
            val language = item?.sourceLanguageCode ?: services.entry.settings().newBookLanguage.first()
            local.update { current ->
                val opened = current.copy(
                    update = item,
                    action = action,
                    title = item?.title.orEmpty(),
                    language = language,
                )
                opened.copy(kind = opened.kinds.first())
            }
            if (item == null) {
                obstacle = gate.obstacle()
                local.update { it.copy(limit = obstacle) }
            }
            UiTestFixtures.coverImportExample()?.takeIf { ImportSourceKind.TEXT in local.value.kinds }?.let { example ->
                local.update { it.copy(kind = ImportSourceKind.TEXT, text = example) }
                check()
            }
        }
    }

    fun setKind(kind: ImportSourceKind) = local.update { it.choosing(kind) }

    fun pickText(resolver: ContentResolver, uri: Uri) =
        local.update { it.copy(text = ImportSource.of(resolver, uri), error = null) }

    fun pickAudio(resolver: ContentResolver, uri: Uri) =
        local.update { it.copy(audio = ImportSource.of(resolver, uri), error = null) }

    fun pickArchive(resolver: ContentResolver, uri: Uri) =
        local.update { it.copy(archive = ImportSource.of(resolver, uri), error = null) }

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
                    ImportSourceKind.AUDIO -> service.previewFiles(current.audio, null)
                    ImportSourceKind.PACKAGE -> synchronizationPackage(service, current.archive!!)
                }
                local.update { it.reviewing(preview) }
                refreshVocabulary()
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(step = WizardStep.CHOOSE, error = error.localizableMessage) }
            }
        }
    }

    /** An archive with a manifest; the files of any other one are dropped at once. */
    private suspend fun synchronizationPackage(
        service: BookImportService,
        archive: ImportSource,
    ): BookImportService.Preview {
        val preview = service.previewArchive(archive)
        if (preview.isManifestPackage) return preview
        service.cancel(preview)
        throw BookImportException("Synchronization requires a complete package with a manifest, text and audio.")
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

    fun setCover(choice: CoverChoice) = local.update { it.copy(cover = choice) }

    fun pickCover(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            try {
                val data = withContext(Dispatchers.IO) { BookCoverService.load(ImportSource.of(resolver, uri)) }
                local.update { it.copy(cover = CoverChoice.Custom(data), error = null) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(error = error.localizableMessage) }
            }
        }
    }

    fun dismissLimit() {
        local.update { it.copy(limit = null) }
        // Premium may have been bought on the limits page.
        if (obstacle != null) viewModelScope.launch { obstacle = gate.obstacle() }
    }

    /** Asked before files are chosen. False, with the limits page shown again, while the book has no place. */
    fun mayChooseFiles(): Boolean {
        val current = obstacle ?: return true
        local.update { it.copy(limit = current) }
        return false
    }

    /** "Effect on this book": the words of the chosen text against the studied vocabulary. */
    fun refreshVocabulary() {
        vocabularyJob?.cancel()
        val current = local.value
        val preview = current.preview ?: return
        if (!current.hasText) {
            return
        }
        local.update { it.copy(statistics = null, reviewedFingerprint = null, vocabularyError = null) }
        vocabularyJob = viewModelScope.launch {
            try {
                val words = services.entry.importer().wizardPreview(preview, preview.selectedTranscript)
                val statistics = services.entry.vocabulary().statistics(words.words, current.language)
                local.update { it.copy(statistics = statistics, reviewedFingerprint = words.fingerprint, vocabularyError = null) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(statistics = null, reviewedFingerprint = null, vocabularyError = error.localizableMessage) }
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
            orderedTracks = current.tracks,
            transcriptPath = preview.selectedTranscript,
            coverSelection = when (val cover = current.cover) {
                is CoverChoice.Bundled -> cover.name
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
                    services.entry.settings().setNewBookLanguage(current.language)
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
                local.update { it.copy(step = WizardStep.REVIEW, error = error.localizableMessage) }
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
            services.finishLater { runCatching { it.bookImport().cancel(preview) } }
        }
    }
}
