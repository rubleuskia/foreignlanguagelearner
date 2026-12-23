package com.rubleuskia.foreignlanguagelearner.ui.youtube

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.youtube.YouTubeImport
import com.rubleuskia.foreignlanguagelearner.di.YouTubeServices
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/** Which part of `YouTubeImportView` is on screen: the link form, the capture browser, or the captured payload. */
sealed class YouTubeImportStage {
    data object Link : YouTubeImportStage()

    data class Browser(val videoID: String?) : YouTubeImportStage()

    data class Review(val payload: YouTubeImport) : YouTubeImportStage()
}

data class YouTubeImportUiState(
    val link: String = "",
    val stage: YouTubeImportStage = YouTubeImportStage.Link,
    /** The primary subtag of the captured subtitles, the language the item gets. */
    val language: String = "en",
    val busy: Boolean = false,
    /** The English key of the error, localized by the screen. */
    val error: String? = null,
    /** The item whose subtitles are being replaced, else null for a new import. */
    val replacingItemID: UUID? = null,
    /** Set once the item was saved; the screen closes. */
    val done: Boolean = false,
) {
    val payload: YouTubeImport? get() = (stage as? YouTubeImportStage.Review)?.payload
    val canSave: Boolean get() = !busy && SourceLanguage.isSupported(language)
}

/**
 * The import flow of `YouTubeImportView`: paste a link or browse, capture, review, save as a new item or as the
 * replacement subtitles of [Route.YouTubeImport.replacingItemID]. The WebView stays in the screen; the view model
 * sees only the JSON the capture script returned.
 */
@HiltViewModel
class YouTubeImportViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val services: YouTubeServices,
) : ViewModel() {
    private val route = handle.toRoute<Route.YouTubeImport>()
    private val replacingItemID: UUID? = route.replacingItemID?.let(UUID::fromString)
    private val local = MutableStateFlow(YouTubeImportUiState(replacingItemID = replacingItemID))
    private var replacementRevision: String? = null
    private var saveJob: Job? = null

    val state: StateFlow<YouTubeImportUiState> = local

    init {
        viewModelScope.launch {
            // The revision the replacement started from: a book that changes meanwhile refuses the update.
            replacingItemID?.let { id ->
                val item = services.entry.libraryRepository().item(id)
                replacementRevision = item?.resourceRevision
                local.update { it.copy(stage = YouTubeImportStage.Browser(item?.youtubeVideoID)) }
            }
            route.url?.let { url -> setLink(url).also { open() } }
        }
    }

    fun setLink(value: String) = local.update { it.copy(link = value) }

    /** "Open video": the browser on the pasted link, or the iOS message for anything else. */
    fun open() {
        val id = YouTubeImport.videoID(local.value.link)
        if (id == null) {
            local.update { it.copy(error = "Enter a valid HTTPS YouTube video link.") }
            return
        }
        local.update { it.copy(error = null, stage = YouTubeImportStage.Browser(id)) }
    }

    /** "Open YouTube": the browser on the mobile home page. */
    fun browse() = local.update { it.copy(error = null, stage = YouTubeImportStage.Browser(null)) }

    fun captureStarted() = local.update { it.copy(busy = true, error = null) }

    /** What `captureYouTube()` returned, as JSON: a payload to review, or the script's error. */
    fun captureFinished(json: String) {
        val result = runCatching { YouTubeImport.fromCapture(json) }
        result.onSuccess(::accept)
        result.onFailure { failure -> local.update { it.copy(busy = false, error = failure.message) } }
    }

    /** "Choose different subtitles": back to the browser on the same video. */
    fun chooseDifferent() {
        val payload = local.value.payload ?: return
        local.update { it.copy(error = null, stage = YouTubeImportStage.Browser(payload.videoID)) }
    }

    /** "Add to library" or "Replace subtitles". */
    fun save() {
        val current = local.value
        val payload = current.payload ?: return
        if (current.busy) return
        local.update { it.copy(busy = true, error = null) }
        saveJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val replacing = replacingItemID
                    if (replacing != null) {
                        services.entry.transcriptUpdates().replace(payload, current.language, replacing, replacementRevision)
                    } else {
                        services.entry.imports().add(payload, current.language)
                    }
                }
                local.update { it.copy(busy = false, done = true) }
            } catch (exception: CancellationException) {
                throw exception
            } catch (@Suppress("TooGenericExceptionCaught") exception: Exception) {
                local.update { it.copy(busy = false, error = exception.message ?: exception.toString()) }
            }
        }
    }

    private fun accept(payload: YouTubeImport) {
        val code = payload.primaryLanguage
        val error = if (SourceLanguage.isSupported(code)) {
            null
        } else {
            "This subtitle language is not supported. Choose another subtitle language in YouTube."
        }
        local.update {
            it.copy(busy = false, stage = YouTubeImportStage.Review(payload), language = code, error = error)
        }
    }

    override fun onCleared() {
        saveJob?.cancel()
    }
}
