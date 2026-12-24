package com.rubleuskia.foreignlanguagelearner.ui.library

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.data.backup.BackupImportPreview
import com.rubleuskia.foreignlanguagelearner.data.backup.LibraryBackupService
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.di.TranslationServices
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject

data class BackupUiState(
    val preparing: Boolean = false,
    val mode: DictionaryImportMode = DictionaryImportMode.RESTORE,
    val preview: BackupImportPreview? = null,
    val error: LocalizableMessage? = null,
    val restoreError: LocalizableMessage? = null,
    /** What the last restore or dictionary import did; shown once, after the preview closes. */
    val completion: LocalizableMessage? = null,
)

/** Export and import of library backups and older dictionary JSON (`LibraryBackupMenu` on iOS). */
@HiltViewModel
class BackupViewModel @Inject constructor(
    private val services: ProfileServices,
    private val translation: TranslationServices,
) : ViewModel() {
    private val service: LibraryBackupService get() = services.entry.backup()
    private val local = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = local
    val vocabularyReady: StateFlow<Boolean> = services.entry.vocabulary().state.map { it.ready }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), services.entry.vocabulary().ready)

    /** `library-backup-YYYY-MM-DD.json`, the default name of the save sheet. */
    fun exportFileName(): String = "library-backup-${LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)}.json"

    fun setMode(mode: DictionaryImportMode) = local.update { it.copy(mode = mode) }

    /** The save sheet returned a document: the backup is built off the main thread and written into it. */
    fun export(resolver: ContentResolver, target: Uri) {
        if (local.value.preparing) return
        local.update { it.copy(preparing = true) }
        viewModelScope.launch {
            try {
                if (!services.entry.vocabulary().ready) {
                    throw ReadingVocabularyException(ReadingVocabularyError.NOT_READY)
                }
                val bytes = service.export()
                write(bytes, resolver, target)
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(error = error.localizableMessage) }
            } finally {
                local.update { it.copy(preparing = false) }
            }
        }
    }

    fun readImport(resolver: ContentResolver, source: Uri) {
        viewModelScope.launch {
            try {
                if (!services.entry.vocabulary().ready) {
                    throw ReadingVocabularyException(ReadingVocabularyError.NOT_READY)
                }
                val preview = service.preview(read(resolver, source), local.value.mode)
                local.update { it.copy(preview = preview) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(error = error.localizableMessage) }
            }
        }
    }

    /**
     * `LibraryBackupMenu.restore`: queued translations of the incoming entries are dropped first, so a result that
     * arrives late cannot overwrite the restored state, and the restored entries still pending are queued afterwards.
     * A library that changed since the review gets a new preview to confirm, and nothing else happens.
     */
    fun restore() {
        val preview = local.value.preview ?: return
        viewModelScope.launch {
            try {
                val current = service.refresh(preview)
                val change = preview.change(current)
                if (change != null) {
                    local.update { it.copy(preview = current, restoreError = change) }
                    return@launch
                }
                val coordinator = translation.entry.dictionaryTranslation()
                incomingEntryIDs(preview).forEach { coordinator.cancel(it) }
                val pending = service.restore(preview)
                services.entry.vocabulary().reload()
                pending.forEach { coordinator.enqueue(it) }
                local.update { it.copy(preview = null, completion = completion(preview)) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(restoreError = error.localizableMessage) }
            }
        }
    }

    private fun completion(preview: BackupImportPreview) = when (preview) {
        is BackupImportPreview.Library -> LocalizableMessage("Library restored.")
        is BackupImportPreview.Dictionary -> LocalizableMessage("Dictionary imported.")
    }

    /** The document the picker returned can be gone or refused; the reason a provider gives is not for the user. */
    private suspend fun write(bytes: ByteArray, resolver: ContentResolver, target: Uri) = withContext(Dispatchers.IO) {
        try {
            resolver.openOutputStream(target, "wt")?.use { it.write(bytes) } ?: throw IOException("no output stream")
        } catch (error: IOException) {
            throw LibraryBackupException("Cannot write the backup.", error)
        } catch (error: SecurityException) {
            throw LibraryBackupException("Cannot write the backup.", error)
        }
    }

    private suspend fun read(resolver: ContentResolver, source: Uri): ByteArray = withContext(Dispatchers.IO) {
        try {
            resolver.openInputStream(source)?.use { readLimited(it, LibraryBackupService.MAXIMUM_BYTES) }
                ?: throw IOException("no input stream")
        } catch (error: IOException) {
            throw LibraryBackupException("Cannot read the backup.", error)
        } catch (error: SecurityException) {
            throw LibraryBackupException("Cannot read the backup.", error)
        }
    }

    private fun incomingEntryIDs(preview: BackupImportPreview): List<UUID> = when (preview) {
        is BackupImportPreview.Library -> preview.plan.dictionary.entries.map { it.id }
        is BackupImportPreview.Dictionary -> preview.plan.document.entries.map { it.id }
    }

    fun dismissPreview() = local.update { it.copy(preview = null, restoreError = null) }

    fun dismissCompletion() = local.update { it.copy(completion = null) }

    fun clearError() = local.update { it.copy(error = null, restoreError = null) }

    private fun readLimited(input: java.io.InputStream, limit: Long): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) throw LibraryBackupException("Library backup exceeds 128 MiB.")
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}
