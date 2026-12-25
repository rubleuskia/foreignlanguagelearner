package com.rubleuskia.foreignlanguagelearner.catalog

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentException
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

/** A catalog import started on the server: the book as listed and the job's latest status (`CatalogModel.Pending`). */
@Serializable
data class PendingImport(val book: CatalogBook, val job: CloudAlignmentJob)

/** Puts a downloaded `.book.zip` into the library under the catalog book's identity. */
fun interface CatalogImporting {
    suspend fun import(archive: File, book: CatalogBook)
}

/** The catalog as the screens see it: one immutable value of the `@Observable` fields of `CatalogModel`. */
data class CatalogState(
    /** The ready shelf first, then the catalog (empty for guests). */
    val books: List<CatalogBook> = emptyList(),
    val pending: Map<String, PendingImport> = emptyMap(),
    val loading: Boolean = false,
    val downloading: Set<String> = emptySet(),
    /** The English message of the last catalog or import failure; the screen localizes it. */
    val error: LocalizableMessage? = null,
    /** The English message of the last ready-shelf failure. */
    val legacyError: LocalizableMessage? = null,
    /**
     * False for guests: they see the free shelf only, and the catalog is not requested.
     * Starts false so a guest never sees the catalog shelves flash before the first reload.
     */
    val hasCatalogAccess: Boolean = false,
    /** Set when the account has no free catalog place left; the screen shows the limits. */
    val limit: LibraryLimit? = null,
    /** Details fetched for the book pages: excerpt and chapters by book id. */
    val details: Map<String, CatalogBook> = emptyMap(),
) {
    /** Books for the shelves. A work inside a collection is reached through it, unless the collection is not offered. */
    val shelfBooks: List<CatalogBook>
        get() {
            val ids = books.mapTo(HashSet()) { it.id }
            return books.filter { it.parentID == null || it.parentID !in ids }
        }

    fun book(id: String): CatalogBook? = books.firstOrNull { it.id == id } ?: pending[id]?.book
}

/**
 * The catalog (`CatalogModel` on iOS): the ready shelf and the Wolne Lektury catalog with a one-hour cache,
 * the imports started on the server (`catalog-imports.json`), their polling and the download of a finished import
 * into the library. One instance per open profile; the screens observe [state].
 *
 * What a tap starts, [start] and [download], runs in the [scope] of the profile: the learner may leave the screen, and
 * a closing profile cancels the work and waits for it.
 *
 * A download started in this session finishes by itself once the job succeeds ([poll]); imports restored from disk
 * wait for the user, and [suspendAutomaticDownloads] stops the automatic ones when the app leaves the foreground.
 */
class CatalogModel(
    private val browser: CatalogBrowsing,
    private val cache: CatalogCache,
    private val importer: CatalogImporting,
    private val directory: File,
    private val scope: CoroutineScope,
    private val catalogAccess: suspend () -> Boolean,
    private val keeper: DownloadKeeper,
    private val now: () -> Instant = { Instant.now() },
) : CatalogPolling {
    private val _state = MutableStateFlow(CatalogState())
    val state: StateFlow<CatalogState> = _state.asStateFlow()

    /** True while a catalog download or import runs: the account must not change meanwhile. */
    val busy: Boolean get() = _state.value.downloading.isNotEmpty()

    private val reloading = Mutex()
    private val polling = Mutex()
    private val snapshotLock = Mutex()
    private var snapshot = CatalogSnapshot()
    private var restored = false
    private val automatic = MutableStateFlow<Set<String>>(emptySet())
    private val stateFile = File(directory, IMPORTS_FILE_NAME)

    init {
        runCatching { json.decodeFromString(pendingSerializer, stateFile.readText()) }.getOrNull()?.let { stored ->
            _state.update { it.copy(pending = stored) }
        }
    }

    @Synchronized
    private fun save() {
        directory.mkdirs()
        val temporary = File(directory, "$IMPORTS_FILE_NAME.tmp")
        temporary.writeText(json.encodeToString(pendingSerializer, _state.value.pending))
        if (!temporary.renameTo(stateFile)) {
            temporary.copyTo(stateFile, overwrite = true)
            temporary.delete()
        }
    }

    /**
     * Shows the cached snapshot at once, then refreshes the catalog and the ready shelf together; with `force` false a
     * shelf fetched less than an hour ago is kept. A second reload while one runs is ignored.
     */
    suspend fun reload(force: Boolean = true) {
        if (!reloading.tryLock()) return
        try {
            _state.update { it.copy(loading = true, error = null, legacyError = null) }
            val access = catalogAccess()
            _state.update { it.copy(hasCatalogAccess = access) }
            if (!restored) {
                cache.load()?.let { saved -> snapshotLock.withLock { snapshot = saved } }
                restored = true
            }
            display()
            val date = now()
            val changed = coroutineScope {
                val catalog = async { refreshCatalog(force, date) }
                val ready = async { refreshReady(force, date) }
                catalog.await() or ready.await()
            }
            if (changed) cache.save(snapshotLock.withLock { snapshot })
        } finally {
            _state.update { it.copy(loading = false) }
            reloading.unlock()
        }
    }

    private suspend fun display(catalog: List<CatalogBook>? = null) {
        val current = snapshotLock.withLock { snapshot }
        _state.update { state ->
            state.copy(
                books = current.ready.map(CatalogBook::ready) +
                    if (state.hasCatalogAccess) catalog ?: current.catalog else emptyList(),
            )
        }
    }

    private suspend fun refreshCatalog(force: Boolean, date: Instant): Boolean {
        // The catalog routes answer only signed-in accounts; asking as a guest would just show "sign in" errors.
        if (!_state.value.hasCatalogAccess) return false
        val current = snapshotLock.withLock { snapshot }
        if (!force && CatalogSnapshot.isFresh(current.catalogDate, date)) return false
        val showPages = current.catalogDate == null
        return try {
            val collected = pages { if (showPages) display(it) }
            snapshotLock.withLock { snapshot = snapshot.copy(catalog = collected, catalogDate = date) }
            display()
            true
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _state.update { it.copy(error = error.localizableMessage) }
            false
        }
    }

    /** Every page of the catalog; a cursor seen twice would loop forever and is refused. */
    private suspend fun pages(onPage: suspend (List<CatalogBook>) -> Unit): List<CatalogBook> {
        val collected = ArrayList<CatalogBook>()
        val seen = HashSet<String>()
        var cursor: String? = null
        do {
            val page = browser.page(cursor)
            collected += page.books
            onPage(collected.toList())
            cursor = page.cursor
            if (cursor != null && !seen.add(cursor)) {
                throw CloudAlignmentException(
                    CloudAlignmentClient.INVALID_CURSOR,
                    CloudAlignmentClient.INVALID_CURSOR_MESSAGE,
                )
            }
        } while (cursor != null)
        return collected
    }

    private suspend fun refreshReady(force: Boolean, date: Instant): Boolean {
        val current = snapshotLock.withLock { snapshot }
        if (!force && CatalogSnapshot.isFresh(current.readyDate, date)) return false
        return try {
            val ready = browser.readyBooks()
            snapshotLock.withLock { snapshot = snapshot.copy(ready = ready, readyDate = date) }
            // Preserve already visible first-load pages while the catalog is still arriving.
            _state.update { state ->
                state.copy(
                    books = ready.map(CatalogBook::ready) +
                        if (state.hasCatalogAccess) state.books.filter { it.prepared == null } else emptyList(),
                )
            }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _state.update { it.copy(legacyError = error.localizableMessage) }
            false
        }
    }

    /** The excerpt and chapters of a catalog book, kept for the session; null when the request failed. */
    suspend fun detail(book: CatalogBook): CatalogBook? {
        _state.value.details[book.id]?.let { return it }
        if (book.chapters != null) return book
        if (book.prepared != null) return null
        return try {
            browser.detail(
                book.id,
            ).also { detail -> _state.update { it.copy(details = it.details + (book.id to detail)) } }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
            null
        }
    }

    /** Asks the server to align the book; the result downloads by itself in this session once the job succeeds. */
    fun start(book: CatalogBook): Job = scope.launch {
        if (book.id in _state.value.downloading) return@launch
        _state.update { it.copy(error = null) }
        try {
            val job = browser.startImport(book.id)
            _state.update { it.copy(pending = it.pending + (book.id to PendingImport(book, job))) }
            withContext(Dispatchers.IO) { save() }
            automatic.update { it + book.id }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            fail(error)
        }
    }

    /** Finished imports now wait for the user: the app left the foreground or the account is changing. */
    override fun suspendAutomaticDownloads() {
        automatic.value = emptySet()
    }

    /** Refreshes every unfinished import and downloads the ones of this session that succeeded; one poll at a time. */
    override suspend fun poll() {
        if (!polling.tryLock()) return
        try {
            for (id in _state.value.pending.keys.toList()) {
                val value = _state.value.pending[id] ?: continue
                try {
                    var job = value.job
                    if (!job.terminal) {
                        job = browser.status(job.id)
                        _state.update { it.copy(pending = it.pending + (id to value.copy(job = job))) }
                        withContext(Dispatchers.IO) { save() }
                    }
                    if (job.succeeded && id in automatic.value) download(value.book).join()
                } catch (error: CancellationException) {
                    throw error
                } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                    fail(error)
                }
            }
        } finally {
            polling.unlock()
        }
    }

    /** Downloads the ready package or the aligned result and puts it into the library. */
    fun download(book: CatalogBook): Job = scope.launch {
        if (!claimDownload(book.id)) return@launch
        keeper.begin()
        var file: File? = null
        try {
            val prepared = book.prepared
            file = if (prepared != null) {
                browser.downloadReady(prepared)
            } else {
                val job = _state.value.pending[book.id]?.job?.takeIf { it.succeeded } ?: return@launch
                browser.downloadResult(job.id)
            }
            importer.import(file, book)
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            fail(error)
        } finally {
            file?.delete()
            keeper.end()
            _state.update { it.copy(downloading = it.downloading - book.id) }
            automatic.update { it - book.id }
        }
    }

    /** A used up limit opens the limits screen instead of an error line. */
    private fun fail(error: Exception) = _state.update {
        if (error is LibraryLimitException) {
            it.copy(limit = error.limit)
        } else {
            it.copy(error = error.localizableMessage)
        }
    }

    fun dismissLimit() = _state.update { it.copy(limit = null) }

    /** One download of a book at a time, whoever asks: a tap or the poll. */
    private fun claimDownload(id: String): Boolean {
        while (true) {
            val state = _state.value
            if (id in state.downloading) return false
            if (_state.compareAndSet(state, state.copy(downloading = state.downloading + id, error = null))) return true
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    private companion object {
        const val IMPORTS_FILE_NAME = "catalog-imports.json"
        val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        }
        val pendingSerializer = MapSerializer(String.serializer(), PendingImport.serializer())
    }
}
