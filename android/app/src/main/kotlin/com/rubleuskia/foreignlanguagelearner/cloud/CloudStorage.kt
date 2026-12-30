package com.rubleuskia.foreignlanguagelearner.cloud

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** "Books in the cloud" as the page sees it. */
data class CloudStorageState(
    /** The person's books in the cloud, the one that holds the most storage first. */
    val books: List<CloudAlignmentJob> = emptyList(),
    /** How much of the storage is used; null until the server said, and when it did not. */
    val usage: CloudAlignmentUsage.Used? = null,
    val loading: Boolean = false,
    /** The books were asked for and the server answered. */
    val loaded: Boolean = false,
    /** The book that is being deleted. */
    val deleting: String? = null,
    val error: LocalizableMessage? = null,
)

/**
 * The books a person keeps in the cloud and their deletion, which is what frees the storage: files are never removed
 * by age. It works without Premium. A book deleted here stays in the library of this device.
 */
class CloudStorage(private val alignment: CloudAlignmentModel) {
    private val _state = MutableStateFlow(CloudStorageState())
    val state: StateFlow<CloudStorageState> = _state.asStateFlow()

    suspend fun load() {
        _state.update { it.copy(loading = true, error = null) }
        attempt {
            val books = alignment.stored()
            _state.update { it.copy(books = books, loaded = true) }
            readUsage()
        }
        _state.update { it.copy(loading = false) }
    }

    suspend fun delete(id: String) {
        if (_state.value.deleting != null) return
        _state.update { it.copy(deleting = id, error = null) }
        attempt {
            alignment.deleteFromCloud(id)
            _state.update { state -> state.copy(books = state.books.filter { it.id != id }) }
            readUsage()
        }
        _state.update { it.copy(deleting = null) }
    }

    private suspend fun readUsage() {
        val usage = alignment.usage().storageBytes
        _state.update { it.copy(usage = usage) }
    }

    private suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _state.update { it.copy(error = error.localizableMessage) }
        }
    }
}
