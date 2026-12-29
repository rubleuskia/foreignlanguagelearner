package com.rubleuskia.foreignlanguagelearner.catalog

import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogPage
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

fun catalogBook(
    id: String,
    shelves: List<String> = listOf(
        "novels",
    ),
    parentID: String? = null,
): CatalogBook = CatalogBook(
    id = id,
    title = id,
    language = "pl",
    author = "Author",
    genres = emptyList(),
    shelves = shelves,
    coverURL = null,
    duration = "1:00",
    chapterCount = 1,
    parentID = parentID,
    parentTitle = null,
    sourceURL = "https://wolnelektury.pl/katalog/lektura/$id/",
    sourceVersion = "v1",
)

fun alignmentJob(id: String, status: String, progress: Int = 0): CloudAlignmentJob =
    CloudAlignmentJob(jobId = id, title = "Book", language = "pl", status = status, progress = progress)

/** A one-shot barrier: [enter] parks until [release]; [waitUntilEntered] parks until someone entered. */
class Gate {
    private val entered = CompletableDeferred<Unit>()
    private val released = CompletableDeferred<Unit>()

    suspend fun enter() {
        entered.complete(Unit)
        released.await()
    }

    suspend fun waitUntilEntered() = entered.await()

    fun release() {
        released.complete(Unit)
    }
}

/** The fake network of the catalog tests: scripted pages, a ready shelf, job statuses and downloads. */
class FakeBrowser(
    pages: List<Result<CatalogPage>> = emptyList(),
    private val gate: Gate? = null,
    private val ready: List<LibraryBook> = emptyList(),
    private val failReady: Boolean = false,
    private val directory: File? = null,
) : CatalogBrowsing {
    private val pages = pages.toMutableList()
    val cursors = ArrayList<String?>()

    /** Whether each page was asked for with an account. */
    val viewers = ArrayList<Boolean>()
    var readyCalls = 0
        private set
    private val readyReturned = CompletableDeferred<Unit>()
    val statuses = HashMap<String, MutableList<CloudAlignmentJob>>()
    val started = ArrayList<String>()
    val downloaded = ArrayList<String>()

    override suspend fun page(cursor: String?, signedIn: Boolean): CatalogPage {
        viewers += signedIn
        cursors += cursor
        if (cursors.size == 2) gate?.enter()
        if (pages.isEmpty()) throw IOException("Bad server response")
        return pages.removeAt(0).getOrThrow()
    }

    override suspend fun readyBooks(): List<LibraryBook> {
        readyCalls += 1
        readyReturned.complete(Unit)
        if (failReady) throw IOException("Not connected to the internet")
        return ready
    }

    suspend fun waitUntilReadyReturned() = readyReturned.await()

    override suspend fun detail(id: String, signedIn: Boolean): CatalogBook = catalogBook(
        id,
    ).copy(excerpt = "Lorem", chapters = listOf("I", "II"))

    override suspend fun startImport(id: String): CloudAlignmentJob {
        started += id
        return statuses[id]?.removeAt(0) ?: alignmentJob("job-$id", "queued")
    }

    override suspend fun status(jobId: String): CloudAlignmentJob {
        val id = jobId.removePrefix("job-")
        val scripted = statuses[id]
        return if (scripted.isNullOrEmpty()) alignmentJob(jobId, "aligning") else scripted.removeAt(0)
    }

    override suspend fun downloadResult(jobId: String): File {
        downloaded += jobId
        return File(checkNotNull(directory), "result-$jobId.zip").apply { writeText(jobId) }
    }

    override suspend fun downloadReady(book: LibraryBook): File {
        downloaded += book.id
        return File(checkNotNull(directory), "ready-${book.id}.zip").apply { writeText(book.id) }
    }
}

/** Counts what keeps the app running: the downloads under way and whether there was any. */
class RecordingKeeper : DownloadKeeper {
    private val begun = AtomicInteger()
    private val ended = AtomicInteger()
    val total: Int get() = begun.get()
    val active: Int get() = begun.get() - ended.get()

    override fun begin() {
        begun.incrementAndGet()
    }

    override fun end() {
        ended.incrementAndGet()
    }
}
