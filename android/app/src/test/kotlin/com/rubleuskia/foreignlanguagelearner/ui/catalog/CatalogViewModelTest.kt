package com.rubleuskia.foreignlanguagelearner.ui.catalog

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogCache
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogModel
import com.rubleuskia.foreignlanguagelearner.catalog.FakeBrowser
import com.rubleuskia.foreignlanguagelearner.catalog.catalogBook
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentImporter
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentModel
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryFileTransactionService
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.di.CatalogEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.CatalogPoller
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import javax.inject.Provider

/** The catalog view model over the model, an in-memory library and a fake browser: filters and "Open book". */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CatalogViewModelTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var database: ProfileDatabase
    private lateinit var services: CatalogServices
    private lateinit var browser: FakeBrowser

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        val storage = ProfileStorage(ProfileStorage.Roots(File(folder.root, "files"), File(folder.root, "caches")))
        val paths = LibraryPaths(storage, AccountProfile.GUEST_ID)
        val repository = LibraryRepository(database, paths, LibraryFileTransactionService(paths))
        val ready = LibraryBook("maly-ksiaze", "Mały Książę", "pl", 1, "a")
        browser = FakeBrowser(
            pages = listOf(
                Result.success(
                    CatalogPage(listOf(catalogBook("lalka").copy(title = "Lalka"), catalogBook("ballady", listOf("poetry"))), null),
                ),
            ),
            ready = listOf(ready),
        )
        val model = CatalogModel(browser, CatalogCache(File(folder.root, "cache")), { _, _ -> }, folder.root, { true })
        services = object : CatalogServices {
            override val entry = object : CatalogEntryPoint {
                override fun catalog() = model
                override fun cloudAlignment(): CloudAlignmentModel = error("unused")
                override fun cloudImporter(): CloudAlignmentImporter = error("unused")
                override fun libraryRepository() = repository
            }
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
        val viewModel = CatalogViewModel(services, CatalogPoller(ProfileScopeManager(Provider { error("unused") })))
        val loaded = viewModel.await { it.catalog.books.size == 3 }
        assertEquals(listOf("maly-ksiaze", "lalka", "ballady"), loaded.filtered.map { it.id })
        assertEquals(listOf(null), browser.cursors)
        viewModel.setGenre("poetry")
        assertEquals(listOf("ballady"), viewModel.await { it.genre == "poetry" }.filtered.map { it.id })
        viewModel.setGenre(null)
        viewModel.setSearch("lal")
        assertEquals(listOf("lalka"), viewModel.await { it.search == "lal" }.filtered.map { it.id })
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

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
