package com.rubleuskia.foreignlanguagelearner.catalog

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogPage
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentException
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant

/** `CatalogLoadingTests` and the import bookkeeping of `CatalogModel`. */
class CatalogModelTest {
    @get:Rule val folder = TemporaryFolder()
    private val date = Instant.ofEpochSecond(1_800_000_000)
    private val keeper = RecordingKeeper()
    private val profile = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val imported = ArrayList<Pair<String, String>>()
    private val importer = CatalogImporting { archive, book -> imported += book.id to archive.readText() }

    private fun page(vararg books: CatalogBook, cursor: String? = null) = Result.success(
        CatalogPage(books.toList(), cursor),
    )

    private fun model(
        browser: CatalogBrowsing,
        cache: CatalogCache = CatalogCache(folder.root),
        access: Boolean = true,
        premium: Boolean? = null,
        now: Instant = date,
    ) = CatalogModel(browser, cache, importer, folder.root, profile, { access }, flowOf(premium), keeper) { now }

    private suspend fun CatalogModel.ids(): List<String> = state.value.books.map { it.id }

    @Test fun relaunchShowsFreshCacheWithoutNetwork() = runBlocking {
        CatalogCache(
            folder.root,
        ).save(CatalogSnapshot(catalog = listOf(catalogBook("saved")), catalogDate = date, readyDate = date))
        val browser = FakeBrowser()
        val model = model(browser)
        model.reload(force = false)
        assertEquals(listOf("saved"), model.ids())
        assertEquals(0, browser.cursors.size)
        assertEquals(0, browser.readyCalls)
        assertNull(model.state.value.error)
    }

    private fun free(id: String) = LibraryBook(
        id = id,
        title = id,
        language = "pl",
        bytes = 1,
        sha256 = "a",
    )

    @Test fun aGuestSeesTheWholeOpenCatalogAndNeedsPremiumForIt() = runBlocking {
        val browser = FakeBrowser(
            pages = listOf(page(catalogBook("first"), cursor = "next"), page(catalogBook("second"))),
            ready = listOf(free("free")),
        )
        val model = model(browser, access = false)
        model.reload()
        val state = model.state.value
        assertFalse(state.hasCatalogAccess)
        assertEquals(listOf("free", "first", "second"), model.ids())
        assertNull(state.error)
        assertEquals("without the account routes", listOf(false, false), browser.viewers)
        assertTrue(state.marksAccess)
        assertEquals(listOf(false, true, true), state.books.map(state::needsPremium))
        assertEquals(false, CatalogCache(folder.root).load()?.catalogSignedIn)
    }

    /** The catalog of an account is not for a guest; the open one is shown to an account until its own arrives. */
    @Test fun theCatalogOfAGuestAndOfAnAccountAreKeptApart() = runBlocking {
        suspend fun reload(saved: Boolean?, access: Boolean, browser: FakeBrowser): List<String> {
            CatalogCache(folder.root).save(
                CatalogSnapshot(
                    listOf(catalogBook("saved")),
                    catalogDate = date,
                    readyDate = date,
                    catalogSignedIn = saved,
                ),
            )
            val model = model(browser, access = access)
            model.reload(force = false)
            return model.ids()
        }
        fun remote() = FakeBrowser(pages = listOf(page(catalogBook("remote"))))
        fun offline() = FakeBrowser(pages = listOf(Result.failure(IOException("offline"))))
        // The same viewer is served from the cache.
        for ((saved, access) in listOf(true to true, false to false)) {
            val browser = remote()
            assertEquals(listOf("saved"), reload(saved, access, browser))
            assertTrue(browser.viewers.isEmpty())
        }
        assertEquals(listOf("remote"), reload(saved = true, access = false, remote()))
        assertEquals(emptyList<String>(), reload(saved = true, access = false, offline()))
        assertEquals(listOf("remote"), reload(saved = false, access = true, remote()))
        assertEquals(listOf("saved"), reload(saved = false, access = true, offline()))
    }

    /** The free book stands for its twin in the catalog and takes from it what the free list does not have. */
    @Test fun aFreeBookStandsForItsTwinInTheCatalog() = runBlocking {
        val twin = catalogBook("wl-katarynka", shelves = listOf("novels")).copy(
            coverURL = "https://wolnelektury.pl/cover.jpg",
            sourceURL = "https://wolnelektury.pl/katalog/lektura/katarynka/",
        )
        val browser = FakeBrowser(pages = listOf(page(twin, catalogBook("lalka"))), ready = listOf(free("katarynka")))
        val model = model(browser)
        model.reload()
        assertEquals(listOf("katarynka", "lalka"), model.ids())
        val book = model.state.value.book("wl-katarynka")
        assertEquals("a link to the twin opens the free book", "katarynka", book?.id)
        assertEquals(
            "the cover the library names goes before the twin's",
            "https://wolnelektury.pl/media/book/cover/katarynka.jpg",
            book?.coverURL,
        )
        assertTrue(book?.shelves.orEmpty().contains("novels"))
        // The twin stays in the cache: the free books may change without the catalog.
        assertEquals(listOf("wl-katarynka", "lalka"), CatalogCache(folder.root).load()?.catalog?.map { it.id })
    }

    @Test fun aBookOfTheCatalogOpensThePremiumPageWithoutPremium() = runBlocking {
        for ((premium, needs) in listOf(false to true, true to false, null to false)) {
            val browser = FakeBrowser(directory = folder.newFolder())
            val model = model(browser, CatalogCache(folder.newFolder()), premium = premium)
            model.reload()
            assertEquals("$premium", needs, model.state.value.marksAccess)
            model.start(catalogBook("lalka")).join()
            assertEquals("$premium", LibraryLimit.CATALOG_BOOK.takeIf { needs }, model.state.value.limit)
            assertEquals("$premium", if (needs) emptyList() else listOf("lalka"), browser.started)
        }
    }

    @Test fun cancelledReloadIsNotShownAsAnError() = runBlocking {
        val gate = Gate()
        val browser = FakeBrowser(pages = listOf(page(catalogBook("first"), cursor = "next")), gate = gate)
        val model = model(browser)
        val job = launch(Dispatchers.IO) { model.reload() }
        gate.waitUntilEntered()
        job.cancel()
        runCatching { job.join() }
        assertNull(model.state.value.error)
        assertFalse(model.state.value.loading)
        assertNull(CatalogCache(folder.root).load())
    }

    @Test fun staleCacheRemainsVisibleWhenOffline() = runBlocking {
        val old = date.minusSeconds(7200)
        CatalogCache(
            folder.root,
        ).save(CatalogSnapshot(catalog = listOf(catalogBook("saved")), catalogDate = old, readyDate = old))
        val browser = FakeBrowser(pages = listOf(Result.failure(IOException("Not connected"))), failReady = true)
        val model = model(browser)
        model.reload(force = false)
        assertEquals(listOf("saved"), model.ids())
        assertNotNull(model.state.value.error)
        assertNotNull(model.state.value.legacyError)
        assertEquals(old, CatalogCache(folder.root).load()?.catalogDate)
    }

    @Test fun firstPagesAndReadyBooksAppearBeforeRemainingPagesFinish() = runBlocking {
        val gate = Gate()
        val ready = LibraryBook(
            id = "ready",
            title = "Ready",
            language = "pl",
            bytes = 1,
            sha256 = "hash",
            author = "Author",
        )
        val browser = FakeBrowser(
            pages = listOf(page(catalogBook("first"), cursor = "next"), page(catalogBook("second"))),
            gate = gate,
            ready = listOf(ready),
        )
        val model = model(browser)
        val loading = launch(Dispatchers.IO) { model.reload() }
        gate.waitUntilEntered()
        assertTrue(model.ids().contains("first"))
        // Ready books must not wait behind the remaining catalog pages.
        browser.waitUntilReadyReturned()
        withTimeout(5_000) { model.state.first { state -> state.books.any { it.id == "ready" } } }
        assertTrue(model.state.value.loading)
        assertNull(CatalogCache(folder.root).load())
        gate.release()
        loading.join()
        assertEquals(listOf("ready", "first", "second"), model.ids())
        assertEquals(listOf("first", "second"), CatalogCache(folder.root).load()?.catalog?.map { it.id })
        assertEquals(listOf(null, "next"), browser.cursors)
    }

    @Test fun forcedRefreshKeepsCompleteSnapshotUntilReplacementIsReady() = runBlocking {
        val gate = Gate()
        CatalogCache(
            folder.root,
        ).save(CatalogSnapshot(catalog = listOf(catalogBook("old")), catalogDate = date, readyDate = date))
        val browser = FakeBrowser(pages = listOf(page(catalogBook("new"), cursor = "next"), page()), gate = gate)
        val model = model(browser)
        val loading = launch(Dispatchers.IO) { model.reload() }
        gate.waitUntilEntered()
        assertEquals(listOf("old"), model.ids())
        gate.release()
        loading.join()
        assertEquals(listOf("new"), model.ids())
        assertEquals(listOf("new"), CatalogCache(folder.root).load()?.catalog?.map { it.id })
    }

    @Test fun failedPaginationDoesNotCachePartialCatalog() = runBlocking {
        val browser = FakeBrowser(
            pages = listOf(page(catalogBook("partial"), cursor = "next"), Result.failure(IOException("Lost"))),
        )
        val model = model(browser)
        model.reload()
        assertEquals(listOf("partial"), model.ids())
        assertNotNull(model.state.value.error)
        val stored = CatalogCache(folder.root).load()
        assertNull(stored?.catalogDate)
        assertTrue(stored?.catalog?.isEmpty() == true)
    }

    @Test fun repeatedCursorIsRefusedInsteadOfLoopingForever() = runBlocking {
        val browser = FakeBrowser(
            pages = listOf(page(catalogBook("first"), cursor = "next"), page(catalogBook("second"), cursor = "next")),
        )
        val model = model(browser)
        model.reload()
        assertEquals(LocalizableMessage("Invalid catalog cursor."), model.state.value.error)
        assertEquals(2, browser.cursors.size)
    }

    @Test fun emptySuccessfulRefreshClearsRemovedBooksAndCachesEmptyResult() = runBlocking {
        CatalogCache(
            folder.root,
        ).save(CatalogSnapshot(catalog = listOf(catalogBook("removed")), catalogDate = date, readyDate = date))
        val browser = FakeBrowser(pages = listOf(page()))
        val model = model(browser)
        model.reload()
        model.reload(force = false)
        assertTrue(model.ids().isEmpty())
        assertEquals(1, browser.cursors.size)
        assertEquals(1, browser.readyCalls)
    }

    @Test fun importStartedInThisSessionIsDownloadedOnceItSucceedsAndRecordedOnDisk() = runBlocking {
        val browser = FakeBrowser(directory = folder.root)
        browser.statuses["lalka"] = mutableListOf(
            alignmentJob("job-lalka", "queued"),
            alignmentJob("job-lalka", "aligning", 40),
            alignmentJob("job-lalka", "succeeded", 100),
        )
        val model = model(browser)
        model.start(catalogBook("lalka")).join()
        assertEquals(listOf("lalka"), browser.started)
        assertEquals("queued", model.state.value.pending["lalka"]?.job?.status)
        val file = File(folder.root, "catalog-imports.json")
        assertTrue(file.readText(), file.readText().contains("\"job_id\":\"job-lalka\""))
        model.poll()
        assertEquals(40, model.state.value.pending["lalka"]?.job?.progress)
        assertTrue(imported.isEmpty())
        model.poll()
        assertEquals(listOf("lalka" to "job-lalka"), imported)
        assertEquals(listOf("job-lalka"), browser.downloaded)
        assertFalse(File(folder.root, "result-job-lalka.zip").exists())
        // A terminal job is not asked again, and the download does not repeat.
        model.poll()
        assertEquals(1, imported.size)
        assertFalse(model.busy)
    }

    @Test fun aRefusalForWantOfPremiumOpensItsPageInsteadOfAnError() = runBlocking {
        val full = object : CatalogBrowsing by FakeBrowser(directory = folder.root) {
            override suspend fun startImport(id: String) = throw LibraryLimitException(LibraryLimit.PREMIUM_REQUIRED)
            override suspend fun downloadReady(
                book: LibraryBook,
            ) = throw LibraryLimitException(LibraryLimit.PREMIUM_ENDED)
        }
        val model = model(full)
        model.start(catalogBook("lalka")).join()
        assertEquals(LibraryLimit.CATALOG_BOOK, model.state.value.limit)
        assertNull(model.state.value.error)
        model.dismissLimit()
        assertNull(model.state.value.limit)
        model.download(
            CatalogBook.ready(LibraryBook(id = "ready", title = "Ready", language = "pl", bytes = 1, sha256 = "a")),
        ).join()
        assertEquals(LibraryLimit.PREMIUM_ENDED, model.state.value.limit)
        assertTrue(model.state.value.downloading.isEmpty())
    }

    /** The daily download budget is told as an error of the book, and the poll does not ask for the file again. */
    @Test fun aDownloadOverTheDailyBudgetIsToldAndNotRepeated() = runBlocking {
        var asked = 0
        val browser = FakeBrowser(directory = folder.root)
        val limited = object : CatalogBrowsing by browser {
            override suspend fun downloadResult(jobId: String): File {
                asked += 1
                throw CloudAlignmentException("DOWNLOAD_LIMIT_REACHED")
            }
        }
        browser.statuses["lalka"] = mutableListOf(alignmentJob("job-lalka", "queued"), alignmentJob("job-lalka", "succeeded", 100))
        val model = model(limited)
        model.start(catalogBook("lalka")).join()
        model.poll()
        assertEquals(1, asked)
        assertEquals(
            LocalizableMessage("You have reached today's download limit. Try again tomorrow."),
            model.state.value.error,
        )
        assertNull(model.state.value.limit)
        assertTrue(imported.isEmpty())
        assertTrue(model.state.value.downloading.isEmpty())
        // The finished import waits for the learner, who may ask again tomorrow.
        model.poll()
        assertEquals(1, asked)
        assertTrue(model.state.value.pending["lalka"]?.job?.succeeded == true)
    }

    @Test fun partOfACollectionIsOnTheShelfOnlyWhenTheCollectionIsNotOffered() = runBlocking {
        val part = catalogBook("part").copy(parentID = "collection")
        val lonely = catalogBook("lonely").copy(parentID = "absent")
        val model = model(FakeBrowser(pages = listOf(page(catalogBook("collection"), part, lonely))))
        model.reload()
        assertEquals(listOf("collection", "lonely"), model.state.value.shelfBooks.map { it.id })
    }

    @Test fun restoredImportsAndSuspendedSessionsWaitForTheUser() = runBlocking {
        val browser = FakeBrowser(directory = folder.root)
        browser.statuses["restored"] = mutableListOf(alignmentJob("job-restored", "succeeded", 100))
        browser.statuses["mine"] = mutableListOf(alignmentJob("job-mine", "queued"), alignmentJob("job-mine", "succeeded", 100))
        val first = model(browser)
        first.start(catalogBook("restored")).join()
        // A new process: the pending import comes back from catalog-imports.json, but not the automatic download.
        val second = model(browser)
        assertEquals(setOf("restored"), second.state.value.pending.keys)
        second.start(catalogBook("mine")).join()
        second.suspendAutomaticDownloads()
        second.poll()
        assertEquals("succeeded", second.state.value.pending["restored"]?.job?.status)
        assertEquals("succeeded", second.state.value.pending["mine"]?.job?.status)
        assertTrue(imported.isEmpty())
        // The explicit download still works and clears nothing else.
        second.download(catalogBook("mine")).join()
        assertEquals(listOf("mine" to "job-mine"), imported)
    }

    @Test fun busyWhileADownloadRunsAndReadyBooksUseTheLibraryDownload() = runBlocking {
        val gate = Gate()
        val ready = LibraryBook(id = "ready", title = "Ready", language = "pl", bytes = 1, sha256 = "hash")
        val slow = object : CatalogBrowsing by FakeBrowser(directory = folder.root) {
            override suspend fun downloadReady(book: LibraryBook): File {
                gate.enter()
                return File(folder.root, "ready.zip").apply { writeText("ready") }
            }
        }
        val model = model(slow)
        val job = model.download(CatalogBook.ready(ready))
        gate.waitUntilEntered()
        assertTrue(model.busy)
        assertEquals(setOf("ready"), model.state.value.downloading)
        assertEquals("The app is kept running with the screen off", 1, keeper.active)
        gate.release()
        job.join()
        assertFalse(model.busy)
        assertEquals(0, keeper.active)
        assertEquals(1, keeper.total)
        assertEquals(listOf("ready" to "ready"), imported)
    }

    /** R4-AND1-02: the poll ends with the app in the background; the book it is downloading does not. */
    @Test fun aDownloadOutlivesThePollThatStartedIt() = runBlocking {
        val gate = Gate()
        val browser = FakeBrowser(directory = folder.root)
        browser.statuses["lalka"] = mutableListOf(alignmentJob("job-lalka", "queued"), alignmentJob("job-lalka", "succeeded", 100))
        val slow = object : CatalogBrowsing by browser {
            override suspend fun downloadResult(jobId: String): File {
                gate.enter()
                return browser.downloadResult(jobId)
            }
        }
        val model = model(slow)
        model.start(catalogBook("lalka")).join()
        val poll = launch(Dispatchers.IO) { model.poll() }
        gate.waitUntilEntered()
        poll.cancelAndJoin()
        gate.release()
        withTimeout(5_000) { model.state.first { it.downloading.isEmpty() } }
        assertEquals(listOf("lalka" to "job-lalka"), imported)
    }

    @Test fun detailIsFetchedOnceAndKeptForTheSession() = runBlocking {
        val model = model(FakeBrowser())
        val detail = model.detail(catalogBook("lalka"))
        assertEquals(listOf("I", "II"), detail?.chapters)
        assertEquals("Lorem", model.state.value.details["lalka"]?.excerpt)
        val failing = object : CatalogBrowsing by FakeBrowser() {
            override suspend fun detail(id: String, signedIn: Boolean): CatalogBook = throw IOException("offline")
        }
        assertNull(model(failing).detail(catalogBook("other")))
        val cancelled = object : CatalogBrowsing by FakeBrowser() {
            override suspend fun detail(id: String, signedIn: Boolean): CatalogBook = throw CancellationException(
                "gone",
            )
        }
        yield()
        assertTrue(
            runCatching { model(cancelled).detail(catalogBook("other")) }.exceptionOrNull() is CancellationException,
        )
    }
}
