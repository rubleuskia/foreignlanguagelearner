package com.rubleuskia.foreignlanguagelearner.ui.library

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.core.backup.LibraryBackupException
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyError
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.ReadingVocabularyException
import com.rubleuskia.foreignlanguagelearner.data.backup.BackupImportPreview
import com.rubleuskia.foreignlanguagelearner.data.backup.LibraryBackupService
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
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
import javax.inject.Inject

data class BackupUiState(
    val preparing: Boolean = false,
    val mode: DictionaryImportMode = DictionaryImportMode.RESTORE,
    val preview: BackupImportPreview? = null,
    val error: String? = null,
    val restoreError: String? = null,
)

/** Export and import of library backups and older dictionary JSON (`LibraryBackupMenu` on iOS). */
@HiltViewModel
class BackupViewModel @Inject constructor(private val services: ProfileServices) : ViewModel() {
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
                withContext(Dispatchers.IO) {
                    resolver.openOutputStream(target, "wt")?.use { it.write(bytes) } ?: throw IOException("Cannot write the backup.")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(error = error.message ?: error.toString()) }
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
                val bytes = withContext(Dispatchers.IO) {
                    resolver.openInputStream(source)?.use { input ->
                        readLimited(input, LibraryBackupService.MAXIMUM_BYTES)
                    } ?: throw IOException("Cannot read the backup.")
                }
                val preview = service.preview(bytes, local.value.mode)
                local.update { it.copy(preview = preview) }
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(error = error.message ?: error.toString()) }
            }
        }
    }

    fun restore() {
        val preview = local.value.preview ?: return
        viewModelScope.launch {
            try {
                service.restore(preview)
                services.entry.vocabulary().reload()
                local.update { it.copy(preview = null) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: LibraryBackupException) {
                local.update { it.copy(restoreError = error.message) }
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                local.update { it.copy(restoreError = error.message ?: error.toString()) }
            }
        }
    }

    fun dismissPreview() = local.update { it.copy(preview = null, restoreError = null) }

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
