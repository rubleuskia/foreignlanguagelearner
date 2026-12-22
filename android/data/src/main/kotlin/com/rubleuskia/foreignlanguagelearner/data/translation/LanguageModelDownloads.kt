package com.rubleuskia.foreignlanguagelearner.data.translation

import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The state of one language pair's pack download, for the "Download the language" screen. */
sealed interface ModelDownloadState {
    data object Idle : ModelDownloadState

    data object Downloading : ModelDownloadState

    data object Downloaded : ModelDownloadState

    data class Failed(val reason: TranslationUnavailable.Reason) : ModelDownloadState
}

/**
 * The explicit replacement of Apple's system download prompt: the user asks for a pack, the screen shows progress,
 * and the caller re-queues the entry when the pack arrives. Wi-Fi only unless the user allows cellular data.
 */
class LanguageModelDownloads(private val translator: OnDeviceTranslator, private val scope: CoroutineScope) {
    private val states = MutableStateFlow<Map<String, ModelDownloadState>>(emptyMap())
    private val jobs = HashMap<String, Job>()

    /** Download states keyed by [pairKey]. */
    val state: StateFlow<Map<String, ModelDownloadState>> = states.asStateFlow()

    fun stateOf(sourceLanguage: String, targetLanguage: String): ModelDownloadState =
        states.value[pairKey(sourceLanguage, targetLanguage)] ?: ModelDownloadState.Idle

    /** Starts the download unless one is running; [onDownloaded] runs once the packs are installed. */
    fun download(
        sourceLanguage: String,
        targetLanguage: String,
        allowCellular: Boolean = false,
        onDownloaded: suspend () -> Unit = {},
    ) {
        val key = pairKey(sourceLanguage, targetLanguage)
        if (jobs[key]?.isActive == true) return
        states.update { it + (key to ModelDownloadState.Downloading) }
        jobs[key] = scope.launch {
            try {
                translator.downloadModel(sourceLanguage, targetLanguage, allowCellular)
                states.update { it + (key to ModelDownloadState.Downloaded) }
                onDownloaded()
            } catch (error: CancellationException) {
                states.update { it + (key to ModelDownloadState.Idle) }
                throw error
            } catch (error: TranslationUnavailable) {
                states.update { it + (key to ModelDownloadState.Failed(error.reason)) }
            }
        }
    }

    fun clearFailure(sourceLanguage: String, targetLanguage: String) {
        val key = pairKey(sourceLanguage, targetLanguage)
        states.update { if (it[key] is ModelDownloadState.Failed) it - key else it }
    }

    companion object {
        fun pairKey(sourceLanguage: String, targetLanguage: String): String =
            "${SourceLanguage.canonical(sourceLanguage)}>${SourceLanguage.canonical(targetLanguage)}"
    }
}
