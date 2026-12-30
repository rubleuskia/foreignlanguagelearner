package com.rubleuskia.foreignlanguagelearner.ui.cloud

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.catalog.BuiltinDownloads
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogModel
import com.rubleuskia.foreignlanguagelearner.catalog.alignmentJob
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentImporter
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentModel
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentRemote
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.di.CatalogEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

/**
 * Own audio and text are synchronized only with Premium: the wizard stops a learner without it before any file is
 * chosen and shows the Premium page; the page of a book already sent stays reachable.
 */
@RunWith(RobolectricTestRunner::class)
class CloudAlignmentPremiumGateTest {
    @get:Rule val folder = TemporaryFolder()

    private val profile = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backend = FakePremiumBackend()

    private val remote = object : CloudAlignmentRemote {
        override suspend fun jobs(): List<CloudAlignmentJob> = emptyList()
        override suspend fun status(id: String) = alignmentJob(id, "uploaded")
        override suspend fun create(title: String, language: String, sizeBytes: Long, sha256: String, key: String) =
            error("unused")

        override suspend fun upload(id: String, file: File): CloudAlignmentJob = error("unused")
        override suspend fun complete(id: String) = alignmentJob(id, "uploaded")
        override suspend fun start(id: String): CloudAlignmentJob = error("unused")
        override suspend fun download(id: String): File = error("unused")
        override suspend fun recognize(audioSha256: List<String>): CatalogBook? = error("unused")
        override suspend fun usage(): CloudAlignmentUsage = error("unused")
        override suspend fun delete(id: String) = error("unused")
    }
    private val model by lazy { CloudAlignmentModel(remote, folder.root, profile) }

    private val services = object : CatalogServices {
        override val entry = object : CatalogEntryPoint {
            override fun catalog(): CatalogModel = error("unused")
            override fun builtinDownloads(): BuiltinDownloads = error("unused")
            override fun cloudAlignment() = model
            override fun cloudImporter(): CloudAlignmentImporter = error("unused")
            override fun libraryRepository(): LibraryRepository = error("unused")
        }
    }

    /** Opens the wizard: the gate is asked at once, on the main thread of the test. */
    private fun screen() = CloudAlignmentViewModel(
        services,
        ApplicationProvider.getApplicationContext<Application>(),
        PersonalBookGate(backend, backend),
    )

    private val limit: LibraryLimit? get() = model.state.value.limit

    @After
    fun close() = runBlocking { profile.coroutineContext.job.cancelAndJoin() }

    @Test
    fun aFreeAccountIsLedToPremiumBeforeItChoosesFiles() {
        val screen = screen()
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, limit)

        // The Premium page is closed without a purchase: the file pickers open it again instead of themselves.
        screen.dismissLimit()
        assertNull(limit)
        assertFalse(screen.mayChooseFiles())
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, limit)

        // Premium is bought on that page: the files can be chosen.
        backend.premium = true
        screen.dismissLimit()
        assertNull(limit)
        assertTrue(screen.mayChooseFiles())
        assertNull(limit)
    }

    @Test
    fun premiumChoosesFilesAtOnce() {
        backend.premium = true
        val screen = screen()
        assertNull(limit)
        assertTrue(screen.mayChooseFiles())
        assertNull(limit)
    }

    /** `GET /v1/me` returns no `library` for an operator, who has no limits. */
    @Test
    fun anOperatorChoosesFilesAtOnce() {
        backend.operator = true
        val screen = screen()
        assertNull(limit)
        assertTrue(screen.mayChooseFiles())
    }

    /** The server decides when the draft is created; an unreachable backend stops nobody here. */
    @Test
    fun anUnreachableBackendStopsNobody() {
        backend.unreachable = IOException("offline")
        val screen = screen()
        assertNull(limit)
        assertTrue(screen.mayChooseFiles())
    }

    @Test
    fun aGuestIsLedToPremium() {
        backend.signedIn = false
        val screen = screen()
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, limit)
        screen.dismissLimit()
        assertFalse(screen.mayChooseFiles())
    }

    /** Premium ended after the book was sent: its status and result open without the Premium page. */
    @Test
    fun aBookAlreadySentStaysReachableWithoutPremium() {
        File(folder.root, "draft.json").writeText(
            """{"title":"Book","language":"pl","key":"k",""" +
                """"job":{"job_id":"job-9","title":"Book","language":"pl","status":"succeeded","progress":100}}""",
        )
        screen()
        assertNull(limit)
        assertEquals("succeeded", model.state.value.draft.job?.status)
        assertTrue(model.state.value.hasRequests)
    }
}
