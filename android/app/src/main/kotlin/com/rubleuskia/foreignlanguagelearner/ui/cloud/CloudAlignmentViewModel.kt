package com.rubleuskia.foreignlanguagelearner.ui.cloud

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentModel
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentState
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject

/** The download and import of a finished alignment (`CloudAlignmentStatus` on iOS). */
data class ResultImport(
    val downloading: Boolean = false,
    val error: LocalizableMessage? = null,
    /** The book that just went into the library: the screen opens it once. */
    val imported: LearningItemEntity? = null,
    /** The place the book takes; kept so that a retry does not use another one. */
    val claimId: UUID = UUID.randomUUID(),
    val limit: LibraryLimit? = null,
)

data class CloudAlignmentUiState(
    val alignment: CloudAlignmentState = CloudAlignmentState(),
    val result: ResultImport = ResultImport(),
)

/** The wizard screen over the profile's [CloudAlignmentModel]; the status refreshes every five seconds while shown. */
@HiltViewModel
class CloudAlignmentViewModel @Inject constructor(
    private val services: CatalogServices,
    @ApplicationContext private val context: Context,
    private val gate: PersonalBookGate,
) : ViewModel() {
    private val model: CloudAlignmentModel get() = services.entry.cloudAlignment()
    private val result = MutableStateFlow(ResultImport())
    private var polling: Job? = null

    /** Why this account may not send new files, as the gate last said; asked again when the limits page closes. */
    private var obstacle: LibraryLimit? = null

    val state: StateFlow<CloudAlignmentUiState> = combine(model.state, result) { alignment, result ->
        CloudAlignmentUiState(alignment, result)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        CloudAlignmentUiState(model.state.value),
    )

    val languages: List<String> = LANGUAGES

    init {
        viewModelScope.launch {
            obstacle = gate.alignmentObstacle()
            // A book already sent is followed and imported without Premium: only new files need it.
            if (model.state.value.draft.job == null) model.showLimit(obstacle)
        }
    }

    fun dismissLimit() {
        model.showLimit(null)
        result.update { it.copy(limit = null) }
        // Premium may have been bought on the limits page.
        if (obstacle != null) viewModelScope.launch { obstacle = gate.alignmentObstacle() }
    }

    /**
     * Asked before a file picker opens. False, with the limits page shown again, while the account may not synchronize
     * own files: nothing is chosen, checked or packed only to be refused by the server.
     */
    fun mayChooseFiles(): Boolean {
        val current = obstacle ?: return true
        model.showLimit(current)
        return false
    }

    fun setTitle(title: String) {
        model.setTitle(title)
    }

    fun setLanguage(language: String) {
        model.setLanguage(language)
    }

    fun select(uri: Uri, audio: Boolean) {
        model.select(ImportSource.of(context.contentResolver, uri), audio)
    }

    fun upload() {
        model.upload()
    }

    fun start() {
        model.start()
    }

    fun refresh() {
        viewModelScope.launch { model.refresh() }
    }

    fun reset() {
        model.reset()
    }

    /** The screen is on: `.task(id: scenePhase)` refreshes the status until the screen goes away. */
    fun startPolling() {
        polling?.cancel()
        polling = viewModelScope.launch {
            while (true) {
                if (gate.signedIn()) model.refresh()
                delay(POLL_INTERVAL_MILLIS)
            }
        }
    }

    fun stopPolling() {
        polling?.cancel()
        polling = null
    }

    fun importResult(job: CloudAlignmentJob) {
        if (result.value.downloading) return
        viewModelScope.launch {
            importAlignment(services, gate, result, model, job)
        }
    }

    fun consumeImported() = result.update { it.copy(imported = null) }

    override fun onCleared() {
        stopPolling()
    }

    companion object {
        val LANGUAGES = listOf("en", "fr", "es", "de", "it", "pl")
        const val POLL_INTERVAL_MILLIS = 5_000L
        private const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}

/**
 * Downloads the result of [job] and adds it to the library, reporting through [result]. It belongs to the screen that
 * asked for it: leaving drops the download, as on iOS, where the import opens as a sheet over that screen.
 */
internal suspend fun importAlignment(
    services: CatalogServices,
    gate: PersonalBookGate,
    result: MutableStateFlow<ResultImport>,
    model: CloudAlignmentModel,
    job: CloudAlignmentJob,
) {
    // Taken once: after a change of account the services are those of another profile.
    val importer = services.entry.cloudImporter()
    result.update { it.copy(downloading = true, error = null) }
    var file: File? = null
    try {
        file = model.download(job.id)
        gate.claim(job.personalBookId?.let(UUID::fromString) ?: result.value.claimId)
        val item = importer.import(file, job.language)
        result.update { it.copy(downloading = false, imported = item) }
    } catch (error: CancellationException) {
        result.update { it.copy(downloading = false) }
        throw error
    } catch (error: LibraryLimitException) {
        result.update { it.copy(downloading = false, limit = error.limit) }
    } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
        result.update { it.copy(downloading = false, error = error.localizableMessage) }
    } finally {
        file?.delete()
    }
}

/** One request of the list (`CloudAlignmentJobView`): its latest status, "Generate alignment" and the import. */
data class CloudAlignmentJobUiState(
    val job: CloudAlignmentJob? = null,
    val error: LocalizableMessage? = null,
    val starting: Boolean = false,
    val result: ResultImport = ResultImport(),
)

@HiltViewModel
class CloudAlignmentJobViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val services: CatalogServices,
    private val gate: PersonalBookGate,
) : ViewModel() {
    val id: String = handle.toRoute<Route.CloudAlignmentJob>().id
    private val model: CloudAlignmentModel get() = services.entry.cloudAlignment()
    private val local = MutableStateFlow(CloudAlignmentJobUiState())
    private val result = MutableStateFlow(ResultImport())
    private var polling: Job? = null

    val state: StateFlow<CloudAlignmentJobUiState> = combine(local, result, model.state) { state, result, alignment ->
        state.copy(job = state.job ?: alignment.jobs.firstOrNull { it.id == id }, result = result)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), CloudAlignmentJobUiState())

    /** Polls the job every five seconds until it is terminal, as long as the screen is on. */
    fun startPolling() {
        polling?.cancel()
        polling = viewModelScope.launch {
            do {
                refreshOnce()
                delay(CloudAlignmentViewModel.POLL_INTERVAL_MILLIS)
            } while (local.value.job?.terminal != true)
        }
    }

    private suspend fun refreshOnce() {
        try {
            val latest = model.remoteStatus(id)
            local.update { it.copy(job = latest, error = null) }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            local.update { it.copy(error = error.localizableMessage) }
        }
    }

    fun stopPolling() {
        polling?.cancel()
        polling = null
    }

    fun start() {
        if (local.value.starting) return
        viewModelScope.launch {
            local.update { it.copy(starting = true) }
            try {
                val started = model.remoteStart(id)
                local.update { it.copy(job = started, error = null) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: LibraryLimitException) {
                result.update { it.copy(limit = error.limit) }
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(error = error.localizableMessage) }
            } finally {
                local.update { it.copy(starting = false) }
            }
        }
    }

    fun importResult() {
        val job = state.value.job ?: return
        if (result.value.downloading) return
        viewModelScope.launch { importAlignment(services, gate, result, model, job) }
    }

    fun dismissLimit() = result.update { it.copy(limit = null) }

    fun consumeImported() = result.update { it.copy(imported = null) }

    override fun onCleared() {
        stopPolling()
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
