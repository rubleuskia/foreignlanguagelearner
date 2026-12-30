package com.rubleuskia.foreignlanguagelearner.ui.catalog

import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.catalog.BuiltinDownloads
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogBrowsing
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogCache
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogImporting
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogModel
import com.rubleuskia.foreignlanguagelearner.catalog.FakeBrowser
import com.rubleuskia.foreignlanguagelearner.catalog.Gate
import com.rubleuskia.foreignlanguagelearner.catalog.RecordingKeeper
import com.rubleuskia.foreignlanguagelearner.catalog.catalogBook
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentImporter
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentModel
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryFileTransactionService
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.di.CatalogEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

/** The catalog view model over the model, an in-memory library and a fake browser: filters and "Open book". */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CatalogViewModelTest {
    @get:Rule val folder = TemporaryFolder()
    private val profile = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var database: ProfileDatabase
    private lateinit var repository: LibraryRepository
    private lateinit var services: CatalogServices
    private lateinit var browser: FakeBrowser

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        val storage = ProfileStorage(ProfileStorage.Roots(File(folder.root, "files"), File(folder.root, "caches")))
        val paths = LibraryPaths(storage, AccountProfile.GUEST_ID)
        repository = LibraryRepository(database, paths, LibraryFileTransactionService(paths))
        val ready = LibraryBook("maly-ksiaze", "Mały Książę", "pl", 1, "a")
        browser = FakeBrowser(
            pages = listOf(
                Result.success(
                    CatalogPage(listOf(catalogBook("lalka").copy(title = "Lalka"), catalogBook("ballady", listOf("poetry"))), null),
                ),
            ),
            ready = listOf(ready),
        )
        services = services(model(browser))
    }

    private fun model(browser: CatalogBrowsing, importer: CatalogImporting = CatalogImporting { _, _ -> }) =
        CatalogModel(
            browser = browser,
            cache = CatalogCache(File(folder.root, "cache")),
            importer = importer,
            directory = folder.root,
            scope = profile,
            catalogAccess = { true },
            knownPremium = flowOf(null),
            keeper = RecordingKeeper(),
        )

    private fun services(model: CatalogModel) = object : CatalogServices {
        override val entry = object : CatalogEntryPoint {
            override fun catalog() = model
            override fun builtinDownloads(): BuiltinDownloads = error("unused")
            override fun cloudAlignment(): CloudAlignmentModel = error("unused")
            override fun cloudImporter(): CloudAlignmentImporter = error("unused")
            override fun libraryRepository() = repository
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
    }

    private suspend fun CatalogViewModel.await(predicate: (CatalogUiState) -> Boolean): CatalogUiState =
        withTimeout(TIMEOUT_MILLIS) { state.first { !it.catalog.loading && predicate(it) } }

    @Test
    fun loadsOnCreationFiltersBySearchAndGenreAndFindsTheLibraryBook() = runBlocking {
        val viewModel = CatalogViewModel(services)
        val loaded = viewModel.await { it.catalog.books.size == 3 }
        assertEquals(listOf("maly-ksiaze", "lalka", "ballady"), loaded.filtered.map { it.id })
        assertEquals(listOf(null), browser.cursors)
        viewModel.setGenre("poetry")
        assertEquals(listOf("ballady"), viewModel.await { it.genre == "poetry" }.filtered.map { it.id })
        viewModel.setGenre(null)
        viewModel.setSearch("lal")
        assertEquals(listOf("lalka"), viewModel.await { it.search == "lal" }.filtered.map { it.id })
        // R3-AND1-01: no Polish keyboard is needed.
        viewModel.setSearch("maly ksiaze ")
        assertEquals(listOf("maly-ksiaze"), viewModel.await { it.search == "maly ksiaze " }.filtered.map { it.id })
        val book = loaded.book("maly-ksiaze")!!
        assertNull(loaded.existing(book))
        database.learningItems().upsert(
            LearningItemEntity(
                id = UUID.randomUUID(),
                title = "Mały Książę",
                mediaKind = "text",
                mediaFilename = "",
                transcriptFilename = "text.txt",
                duration = 0.0,
                segments = emptyList(),
                sourceLanguageCode = "pl",
                builtinLibraryID = "maly-ksiaze",
            ),
        )
        assertNotNull(viewModel.await { it.items.isNotEmpty() }.existing(book))
    }

    /** R4-AND1-02 */
    @Test
    fun aBookGoesOnWhenItsPageIsLeftAndTheNextPageShowsIt() = runBlocking<Unit> {
        val gate = Gate()
        val ready = CatalogBook.ready(LibraryBook("maly-ksiaze", "Mały Książę", "pl", 1, "a"))
        val slow = object : CatalogBrowsing by browser {
            override suspend fun downloadReady(book: LibraryBook): File {
                gate.enter()
                return folder.newFile()
            }
        }
        val added = CompletableDeferred<String>()
        val services = services(model(slow) { _, book -> added.complete(book.id) })
        val store = ViewModelStore()
        val page = CatalogViewModel(services).also { store.put("page", it) }
        page.download(ready)
        gate.waitUntilEntered()

        store.clear()

        val again = CatalogViewModel(services)
        assertEquals(setOf("maly-ksiaze"), again.await { it.catalog.downloading.isNotEmpty() }.catalog.downloading)
        gate.release()
        assertEquals("maly-ksiaze", withTimeout(TIMEOUT_MILLIS) { added.await() })
        again.await { it.catalog.downloading.isEmpty() }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
