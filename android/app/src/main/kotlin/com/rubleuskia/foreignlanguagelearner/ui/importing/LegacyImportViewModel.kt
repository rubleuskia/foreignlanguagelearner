package com.rubleuskia.foreignlanguagelearner.ui.importing

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.VocabularyStatistics
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class LegacyImportUiState(
    val media: ImportSource? = null,
    val transcript: ImportSource? = null,
    val language: String = ProfileSettings.DEFAULT_NEW_BOOK_LANGUAGE,
    val split: Boolean = false,
    val partMinutes: Int = DEFAULT_PART_MINUTES,
    val statistics: VocabularyStatistics? = null,
    val reviewedFingerprint: String? = null,
    val vocabularyError: LocalizableMessage? = null,
    val importing: Boolean = false,
    val error: LocalizableMessage? = null,
    val result: LearningItemEntity? = null,
    /** Set when the account has no place for a new own book; the screen shows the limits. */
    val limit: LibraryLimit? = null,
) {
    val canImport: Boolean get() = media != null && transcript != null && reviewedFingerprint != null && !importing

    companion object {
        const val DEFAULT_PART_MINUTES = 10
        const val MIN_PART_MINUTES = 1
        const val MAX_PART_MINUTES = 60
    }
}

/** "Add material": audio or video with an SRT/VTT/TXT transcript, split into parts (`ImportItemView`). */
@HiltViewModel
class LegacyImportViewModel @Inject constructor(
    private val services: ProfileServices,
    private val gate: PersonalBookGate,
) : ViewModel() {
    private val local = MutableStateFlow(LegacyImportUiState())
    val state: StateFlow<LegacyImportUiState> = local
    private var previewJob: Job? = null

    /** Names this new book to the account backend; a retry on the same screen does not use another free place. */
    private val claimId = UUID.randomUUID()

    init {
        viewModelScope.launch {
            val language = services.entry.settings().newBookLanguage.first()
            local.update { it.copy(language = language) }
        }
    }

    fun pickMedia(resolver: ContentResolver, uri: Uri) = local.update {
        it.copy(
            media = ImportSource.of(resolver, uri),
        )
    }

    fun pickTranscript(resolver: ContentResolver, uri: Uri) {
        local.update {
            it.copy(
                transcript = ImportSource.of(resolver, uri),
                statistics = null,
                reviewedFingerprint = null,
                vocabularyError = null,
            )
        }
        refreshPreview()
    }

    fun setLanguage(code: String) {
        local.update { it.copy(language = code) }
        refreshPreview()
    }

    fun setSplit(value: Boolean) = local.update { it.copy(split = value) }

    fun setPartMinutes(value: Int) = local.update {
        it.copy(
            partMinutes = value.coerceIn(LegacyImportUiState.MIN_PART_MINUTES, LegacyImportUiState.MAX_PART_MINUTES),
        )
    }

    fun dismissLimit() = local.update { it.copy(limit = null) }

    fun clearError() = local.update { it.copy(error = null) }

    private fun refreshPreview() {
        previewJob?.cancel()
        val transcript = local.value.transcript ?: return
        val language = local.value.language
        previewJob = viewModelScope.launch {
            try {
                val preview = services.entry.importer().transcriptPreview(transcript)
                val statistics = services.entry.vocabulary().statistics(preview.words, language)
                local.update { it.copy(statistics = statistics, reviewedFingerprint = preview.fingerprint, vocabularyError = null) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(statistics = null, reviewedFingerprint = null, vocabularyError = error.localizableMessage) }
            }
        }
    }

    fun import() {
        val current = local.value
        val media = current.media ?: return
        val transcript = current.transcript ?: return
        if (!current.canImport) return
        // Taken once: after a change of account the services are those of another profile.
        val profile = services.entry
        local.update { it.copy(importing = true, error = null) }
        viewModelScope.launch {
            try {
                profile.settings().setNewBookLanguage(current.language)
                gate.claim(claimId)
                val item = profile.importer().importMedia(
                    mediaSource = media,
                    transcript = transcript,
                    language = current.language,
                    reviewedFingerprint = current.reviewedFingerprint,
                    partMinutes = current.partMinutes.takeIf { current.split },
                )
                local.update { it.copy(importing = false, result = item) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: LibraryLimitException) {
                local.update { it.copy(importing = false, limit = error.limit) }
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(importing = false, error = error.localizableMessage) }
            }
        }
    }
}
