package com.rubleuskia.foreignlanguagelearner.ui.cloud

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.catalog.BuiltinDownloads
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogCache
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogModel
import com.rubleuskia.foreignlanguagelearner.catalog.FakeBrowser
import com.rubleuskia.foreignlanguagelearner.catalog.RecordingKeeper
import com.rubleuskia.foreignlanguagelearner.catalog.catalogBook
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentImporter
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentModel
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentRemote
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.di.CatalogEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogPage
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.premium.premiumGate
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.catalog.CatalogDetailScreen
import com.rubleuskia.foreignlanguagelearner.ui.catalog.CatalogViewModel
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Own audio that is the provider's recording of a prepared catalog book is not synchronized again: the wizard and the
 * page of a request the server ended for that reason say so and lead to the book in the catalog.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class CloudAlignmentCatalogBookTest {
    @get:Rule val folder = TemporaryFolder()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val profile = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sent = ArrayList<String>()
    private var requests = emptyList<CloudAlignmentJob>()

    private val lalka = catalogBook("lalka").copy(title = "Lalka")

    private val remote = object : CloudAlignmentRemote {
        override suspend fun jobs(): List<CloudAlignmentJob> = requests
        override suspend fun status(id: String) = requests.first { it.id == id }
        override suspend fun create(title: String, language: String, sizeBytes: Long, sha256: String, key: String) =
            refuse("create")

        override suspend fun upload(id: String, file: File) = refuse("upload")
        override suspend fun complete(id: String) = refuse("complete")
        override suspend fun start(id: String) = refuse("start")
        override suspend fun download(id: String): File = error("unused")
        override suspend fun recognize(audioSha256: List<String>): CatalogBook? =
            lalka.takeIf { audioSha256 == listOf(ABC_SHA256) }

        override suspend fun usage(): CloudAlignmentUsage = error("unused")
        override suspend fun delete(id: String) = error("unused")
    }
    private val model by lazy { CloudAlignmentModel(remote, folder.root, profile) }

    private fun refuse(call: String): CloudAlignmentJob {
        sent += call
        error("$call was sent")
    }

    /** The catalog as a learner has it who never opened it: nothing cached, the books are still to be fetched. */
    private val catalog by lazy {
        CatalogModel(
            browser = FakeBrowser(listOf(Result.success(CatalogPage(listOf(lalka))))),
            cache = CatalogCache(folder.newFolder("cache")),
            importer = { _, _ -> error("unused") },
            directory = folder.newFolder("catalog"),
            scope = profile,
            catalogAccess = { true },
            knownPremium = flowOf(null),
            keeper = RecordingKeeper(),
        )
    }
    private val library by lazy { MemoryProfile(folder.newFolder("library")) }

    private val services = object : CatalogServices {
        override val entry = object : CatalogEntryPoint {
            override fun catalog(): CatalogModel = catalog
            override fun builtinDownloads(): BuiltinDownloads = error("unused")
            override fun cloudAlignment() = model
            override fun cloudImporter(): CloudAlignmentImporter = error("unused")
            override fun libraryRepository(): LibraryRepository = library.libraryRepository()
        }
    }
    private val gate = premiumGate()
    private val wizard by lazy { CloudAlignmentViewModel(services, compose.activity.application, gate) }

    @After
    fun close() = runBlocking { profile.coroutineContext.job.cancelAndJoin() }

    /** The wizard, the page of a request and the book page of the catalog, as the app opens them. */
    private fun open() = compose.setContent {
        ForeignLanguageLearnerTheme(darkTheme = false) {
            val navigation = rememberNavController()
            NavHost(navigation, startDestination = Route.CloudAlignment) {
                composable<Route.CloudAlignment> { CloudAlignmentScreen(navigation, wizard) }
                composable<Route.CloudAlignmentJob> {
                    CloudAlignmentJobScreen(
                        navigation,
                        viewModel { CloudAlignmentJobViewModel(createSavedStateHandle(), services, gate) },
                    )
                }
                composable<Route.CatalogBook> {
                    val id = it.toRoute<Route.CatalogBook>().id
                    CatalogDetailScreen(navigation, id, viewModel { CatalogViewModel(services) })
                }
            }
        }
    }

    private fun awaitTag(tag: String) = compose.waitUntil(TIMEOUT_MILLIS) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun assertLeadsToTheCatalogBook() {
        awaitTag("alignment.catalogBook")
        compose.onNodeWithTag("alignment.catalogBook")
            .assertTextEquals("This book is already in the catalog, with its audio and text synchronized.")
        compose.onNodeWithTag("alignment.openCatalogBook").performScrollTo().performClick()
        // The page the catalog list opens for this book, with what the server says about it.
        awaitTag("catalog.excerpt")
        compose.onNodeWithTag("catalog.detail").assertExists()
        compose.onAllNodesWithText("Lalka").onFirst().assertExists()
        compose.onNodeWithTag("catalog.start").assertExists()
    }

    private fun failedAsCatalogBook(id: String) = CloudAlignmentJob(
        jobId = id,
        title = "Lalka",
        language = "pl",
        status = "failed",
        progress = 15,
        errorCode = CloudAlignmentJob.CATALOG_BOOK,
        catalogBookId = "lalka",
    )

    @Test
    fun chosenAudioThatIsACatalogBookIsNotSentAndOpensTheBook() {
        val uri = Uri.parse("content://files/Lalka.mp3")
        shadowOf(compose.activity.application.contentResolver)
            .registerInputStreamSupplier(uri) { "abc".byteInputStream() }
        open()
        compose.onNodeWithTag("alignment.upload").assertExists()
        compose.onAllNodesWithTag("alignment.catalogBook").assertCountEquals(0)

        compose.runOnUiThread { wizard.select(uri, audio = true) }
        awaitTag("alignment.catalogBook")
        // Nothing to synchronize for these files: no upload, and asking for one sends nothing.
        compose.onAllNodesWithTag("alignment.upload").assertCountEquals(0)
        runBlocking { model.upload().join() }
        assertNull(model.state.value.draft.job)
        assertEquals(emptyList<String>(), sent)
        assertLeadsToTheCatalogBook()
    }

    /** The app could not ask before the upload, and the server found the same in the files that arrived. */
    @Test
    fun aRequestEndedAsACatalogBookOpensTheBookFromTheWizard() {
        val job = failedAsCatalogBook("job-1")
        requests = listOf(job)
        File(folder.root, "draft.json").writeText(
            """{"title":"Lalka","language":"pl","key":"k","job":{"job_id":"job-1","title":"Lalka","language":"pl",""" +
                """"status":"failed","progress":15,"error_code":"CATALOG_BOOK","catalog_book_id":"lalka"}}""",
        )
        open()
        awaitTag("alignment.catalogBook")
        assertNoFailureAndNothingToRepeat()
        assertLeadsToTheCatalogBook()
    }

    @Test
    fun aRequestEndedAsACatalogBookOpensTheBookFromItsPage() {
        requests = listOf(failedAsCatalogBook("job-2"))
        open()
        awaitTag("alignment.job.job-2")
        compose.onAllNodesWithText("Alignment failed", substring = true).assertCountEquals(0)
        compose.onNodeWithTag("alignment.job.job-2").performScrollTo().performClick()
        awaitTag("alignment.job")
        awaitTag("alignment.catalogBook")
        assertNoFailureAndNothingToRepeat()
        assertLeadsToTheCatalogBook()
    }

    /** Not a failure of the alignment, and nothing that sending the same files again would change. */
    private fun assertNoFailureAndNothingToRepeat() {
        compose.onAllNodesWithText("Alignment failed", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText(
            "Cloud alignment is temporarily unavailable. Please try again.",
            substring = true,
        ).assertCountEquals(0)
        for (tag in listOf("alignment.status", "alignment.generate", "alignment.import", "alignment.upload")) {
            compose.onAllNodesWithTag(tag).assertCountEquals(0)
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
        const val ABC_SHA256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
