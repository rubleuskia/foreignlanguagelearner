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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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
    /** The free books first, then the catalog without them. */
    val books: List<CatalogBook> = emptyList(),
    val pending: Map<String, PendingImport> = emptyMap(),
    val loading: Boolean = false,
    val downloading: Set<String> = emptySet(),
    /** The English message of the last catalog or import failure; the screen localizes it. */
    val error: LocalizableMessage? = null,
    /** The English message of the last ready-shelf failure. */
    val legacyError: LocalizableMessage? = null,
    /** False for guests: they see the open catalog and add its books after signing in. */
    val hasCatalogAccess: Boolean = false,
    /** Whether the account has Premium, as far as the device knows; null for a guest, an operator and an unknown state. */
    val premium: Boolean? = null,
    /** Free books by the id they have in the catalog, which does not list them again. */
    val twins: Map<String, String> = emptyMap(),
    /** Set when the book needs Premium; the screen shows its page. */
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

    /** A free book is found by its id in the catalog too. */
    fun book(id: String): CatalogBook? {
        val listed = twins[id] ?: id
        return books.firstOrNull { it.id == listed } ?: pending[id]?.book
    }

    /** Books are marked "Free" or "Premium" only for a person to whom the difference matters. */
    val marksAccess: Boolean get() = !hasCatalogAccess || premium == false

    /** Every book of the catalog except the free ones waits for Premium, for a guest and for an account without it. */
    fun needsPremium(book: CatalogBook): Boolean = book.prepared == null && marksAccess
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
    private val knownPremium: Flow<Boolean?>,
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

    /** The pages of the catalog on screen: the first load shows them before they are all there. */
    private var shown: List<CatalogBook> = emptyList()
    private var restored = false
    private val automatic = MutableStateFlow<Set<String>>(emptySet())
    private val stateFile = File(directory, IMPORTS_FILE_NAME)

    init {
        runCatching { json.decodeFromString(pendingSerializer, stateFile.readText()) }.getOrNull()?.let { stored ->
            _state.update { it.copy(pending = stored) }
        }
        scope.launch { knownPremium.collect { known -> _state.update { it.copy(premium = known) } } }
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
            val known = knownPremium.first()
            _state.update { it.copy(hasCatalogAccess = access, premium = known) }
            if (!restored) {
                cache.load()?.let { saved -> snapshotLock.withLock { snapshot = saved } }
                restored = true
            }
            snapshotLock.withLock { snapshot = snapshot.forViewer(access) }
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

    /**
     * Another catalog than the one on hand: an account's is not for a guest, an open one is shown until the account's
     * arrives.
     */
    private fun CatalogSnapshot.forViewer(signedIn: Boolean): CatalogSnapshot = copy(
        catalog = if (!signedIn && catalogSignedIn != false) emptyList() else catalog,
        catalogDate = catalogDate.takeIf { (catalogSignedIn ?: true) == signedIn },
    )

    /** Shows the [catalog], by default the last complete one, with the free books. */
    private suspend fun display(catalog: List<CatalogBook>? = null) = snapshotLock.withLock {
        shown = catalog ?: snapshot.catalog
        displayShown()
    }

    /** Under [snapshotLock]: the pages and the free books arrive at the same time. */
    private fun displayShown() {
        val books = CatalogBook.merged(snapshot.ready, shown)
        val free = books.filter { it.prepared != null }.associate { it.sourceURL to it.id }
        val twins = shown.mapNotNull { book -> free[book.sourceURL]?.let { book.id to it } }.toMap()
        _state.update { it.copy(books = books, twins = twins) }
    }

    private suspend fun refreshCatalog(force: Boolean, date: Instant): Boolean {
        val current = snapshotLock.withLock { snapshot }
        if (!force && CatalogSnapshot.isFresh(current.catalogDate, date)) return false
        val showPages = current.catalog.isEmpty()
        val signedIn = _state.value.hasCatalogAccess
        return try {
            val collected = pages(signedIn) { if (showPages) display(it) }
            snapshotLock.withLock {
                snapshot = snapshot.copy(catalog = collected, catalogDate = date, catalogSignedIn = signedIn)
            }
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
    private suspend fun pages(
        signedIn: Boolean,
        onPage: suspend (List<CatalogBook>) -> Unit,
    ): List<CatalogBook> {
        val collected = ArrayList<CatalogBook>()
        val seen = HashSet<String>()
        var cursor: String? = null
        do {
            val page = browser.page(cursor, signedIn)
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
            snapshotLock.withLock {
                snapshot = snapshot.copy(ready = ready, readyDate = date)
                // Preserve already visible first-load pages while the catalog is still arriving.
                displayShown()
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
                _state.value.hasCatalogAccess,
            ).also { detail -> _state.update { it.copy(details = it.details + (book.id to detail)) } }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") error: Exception) {
            null
        }
    }

    /**
     * Asks the server to align the book; the result downloads by itself in this session once the job succeeds. A book
     * that needs Premium opens its page instead.
     */
    fun start(book: CatalogBook): Job = scope.launch {
        if (book.id in _state.value.downloading) return@launch
        if (waitsForPremium(book)) {
            _state.update { it.copy(limit = LibraryLimit.CATALOG_BOOK) }
            return@launch
        }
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

    /**
     * [CatalogState.needsPremium] as of now, not as of the last [reload]: a book page may be open before the catalog
     * was ever loaded in this session, and the account may have changed since.
     */
    private suspend fun waitsForPremium(book: CatalogBook): Boolean {
        if (book.prepared != null) return false
        val access = catalogAccess()
        val known = knownPremium.first()
        _state.update { it.copy(hasCatalogAccess = access, premium = known) }
        return !access || known == false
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

    /**
     * A limit opens the Premium page instead of an error line. The service gives one code for everything that needs
     * Premium; here it is about a book of the catalog.
     */
    private fun fail(error: Exception) = _state.update {
        if (error is LibraryLimitException) {
            it.copy(
                limit = error.limit.takeIf { limit -> limit != LibraryLimit.PREMIUM_REQUIRED } ?: LibraryLimit.CATALOG_BOOK,
            )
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
