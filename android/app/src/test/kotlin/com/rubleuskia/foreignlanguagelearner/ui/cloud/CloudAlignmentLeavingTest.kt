package com.rubleuskia.foreignlanguagelearner.ui.cloud

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.catalog.BuiltinDownloads
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogCache
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogModel
import com.rubleuskia.foreignlanguagelearner.catalog.FakeBrowser
import com.rubleuskia.foreignlanguagelearner.catalog.Gate
import com.rubleuskia.foreignlanguagelearner.catalog.RecordingKeeper
import com.rubleuskia.foreignlanguagelearner.catalog.alignmentJob
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentImporter
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentModel
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentRemote
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileComponent
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileEntryPoint
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.di.AccountModule
import com.rubleuskia.foreignlanguagelearner.di.CatalogEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.premium.premiumGate
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import dagger.hilt.internal.GeneratedComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The files on their way to the synchronization belong to the profile, not to the screen, as on iOS. */
@RunWith(RobolectricTestRunner::class)
class CloudAlignmentLeavingTest {
    @get:Rule val folder = TemporaryFolder()

    private val uploading = Gate()
    private val starting = Gate()
    private val downloading = Gate()
    private val profile = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val directory by lazy { folder.newFolder("CloudAlignment") }
    private val started = mutableListOf<String>()

    private val remote = object : CloudAlignmentRemote {
        override suspend fun jobs(): List<CloudAlignmentJob> = emptyList()
        override suspend fun status(id: String) = alignmentJob(id, "awaiting_upload")
        override suspend fun create(title: String, language: String, sizeBytes: Long, sha256: String, key: String) =
            alignmentJob("job", "awaiting_upload")

        override suspend fun upload(id: String, file: File): CloudAlignmentJob {
            uploading.enter()
            return alignmentJob(id, "uploaded")
        }

        override suspend fun complete(id: String) = alignmentJob(id, "uploaded")
        override suspend fun start(id: String): CloudAlignmentJob {
            starting.enter()
            started += id
            return alignmentJob(id, "queued")
        }

        override suspend fun download(id: String): File {
            downloading.enter()
            return folder.newFile("result.zip").also { file ->
                ZipOutputStream(file.outputStream()).use {
                    it.putNextEntry(ZipEntry("chapter.mp3"))
                    it.write(ByteArray(AUDIO_BYTES))
                }
            }
        }

        override suspend fun recognize(audioSha256: List<String>): CatalogBook? = null

        override suspend fun usage(): CloudAlignmentUsage = error("unused")

        override suspend fun delete(id: String) = error("unused")
    }
    private val model by lazy { CloudAlignmentModel(remote, directory, profile) }

    /** The services of the profile that is open now. */
    private inner class Services(var library: MemoryProfile) : CatalogServices {
        override val entry get() = Entry(library)
    }

    private inner class Entry(private val library: MemoryProfile) : CatalogEntryPoint {
        override fun catalog(): CatalogModel = error("unused")
        override fun builtinDownloads(): BuiltinDownloads = error("unused")
        override fun cloudAlignment() = model
        override fun cloudImporter() = CloudAlignmentImporter(library.bookImport(), library.importer())
        override fun libraryRepository(): LibraryRepository = library.libraryRepository()
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val guest by lazy { MemoryProfile(folder.newFolder("guest")) }
    private val services by lazy { Services(guest) }
    private val screens = ViewModelStore()

    private fun screen(gate: PersonalBookGate = premiumGate()) = CloudAlignmentViewModel(services, context, gate)

    @After
    fun close() {
        screens.clear()
        runBlocking { profile.coroutineContext.job.cancelAndJoin() }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        while (!condition()) {
            check(System.nanoTime() < end) { "$what: ${model.state.value}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(POLL_MILLIS)
        }
    }

    private suspend fun Gate.awaitEntered() =
        withTimeout(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS)) { waitUntilEntered() }

    private suspend fun chooseFiles() {
        val audio = folder.newFile("Lalka.mp3").apply { writeBytes(ByteArray(AUDIO_BYTES)) }
        val text = folder.newFile("Lalka.txt").apply { writeText("Ala ma kota") }
        model.select(ImportSource.of(audio), audio = true).join()
        model.select(ImportSource.of(text), audio = false).join()
    }

    private suspend fun uploadAndLeave() {
        chooseFiles()
        screen().also { screens.put("alignment", it) }.upload()
        uploading.awaitEntered()
        screens.clear()
    }

    @Test
    fun theUploadGoesOnAfterItsScreenIsLeft() = runBlocking {
        uploadAndLeave()
        val again = screen().also { screens.put("alignment", it) }.state.value.alignment
        assertTrue(again.working)
        assertEquals("Uploading files…", again.activity)

        uploading.release()
        await("the upload ends") { !model.busy }
        assertEquals("uploaded", model.state.value.draft.job?.status)
        assertNull(model.state.value.error)
    }

    @Test
    fun aChosenFileIsCheckedAfterItsScreenIsLeft() {
        val reading = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val uri = Uri.parse("content://files/Lalka.txt")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            object : InputStream() {
                private val text = ByteArrayInputStream("Ala ma kota".toByteArray())
                override fun read(): Int = text.read()
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    reading.countDown()
                    proceed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    return text.read(buffer, offset, length)
                }
            }
        }
        screen().also { screens.put("alignment", it) }.select(uri, audio = false)
        await("the file is read") { reading.count == 0L }
        screens.clear()
        proceed.countDown()
        await("the check ends") { !model.busy }
        assertEquals("Lalka.txt", model.state.value.draft.textName)
    }

    @Test
    fun aClosingProfileStopsTheUploadAndKeepsTheDraft() = runBlocking {
        uploadAndLeave()
        profile.coroutineContext.job.cancelAndJoin()
        assertFalse(model.busy)
        uploading.release()

        val reopened = CloudAlignmentModel(remote, directory, this).state.value
        assertEquals("awaiting_upload", reopened.draft.job?.status)
        assertEquals("Lalka.mp3", reopened.draft.audioName)
        assertNull(reopened.error)
    }

    @Test
    fun aRequestOfTheListIsStartedAfterItsPageIsLeft() = runBlocking {
        val page = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val asked = page.async { model.remoteStart("job") }
        starting.awaitEntered()
        asked.cancelAndJoin()
        starting.release()
        await("the request ends") { started == listOf("job") }
    }

    @Test
    fun theAccountWaitsForTheUpload() = runBlocking {
        val catalog = CatalogModel(
            browser = FakeBrowser(),
            cache = CatalogCache(folder.newFolder("cache")),
            importer = { _, _ -> error("unused") },
            directory = folder.newFolder("catalog"),
            scope = profile,
            catalogAccess = { false },
            knownPremium = flowOf(null),
            keeper = RecordingKeeper(),
        )
        val downloads = BuiltinDownloads(
            profile,
            { _, _ -> error("unused") },
            { _, _ -> error("unused") },
            RecordingKeeper(),
        )
        val component = object :
            ProfileComponent,
            GeneratedComponent,
            ProfileEntryPoint by guest,
            CatalogEntryPoint {
            override fun catalog() = catalog
            override fun builtinDownloads() = downloads
            override fun cloudAlignment() = model
            override fun cloudImporter(): CloudAlignmentImporter = error("unused")
            override fun libraryRepository(): LibraryRepository = guest.libraryRepository()
        }
        val profiles: ProfileScopeManager = guest.open(component = component)
        val activity = AccountModule.catalogActivity(profiles)
        assertFalse(activity.isBusy())
        uploadAndLeave()
        assertTrue(activity.isBusy())
        uploading.release()
        await("the upload ends") { !activity.isBusy() }
        profiles.close()
    }

    /** The screen of the previous account may still be waiting for the network when the next profile is open. */
    @Test
    fun aResultNeverReachesTheProfileOpenedMeanwhile() = runBlocking {
        val next = MemoryProfile(folder.newFolder("next"))
        val screen = screen().also { screens.put("alignment", it) }
        screen.importResult(alignmentJob("job", "succeeded"))
        downloading.awaitEntered()
        services.library = next
        downloading.release()
        await("the import ends") {
            runBlocking { (guest.database().learningItems().all() + next.database().learningItems().all()).isNotEmpty() }
        }
        assertEquals(0, next.database().learningItems().all().size)
        assertEquals(1, guest.database().learningItems().all().size)
    }

    /** The service prepared the book while the account had Premium; a request of its own files does need it. */
    @Test
    fun aPreparedResultIsImportedAfterPremiumEnded() = runBlocking {
        val ended = FakePremiumBackend()
        val screen = screen(PersonalBookGate(ended, ended)).also { screens.put("alignment", it) }
        val job = alignmentJob("job", "succeeded")
        // The state of the screen is shared only while somebody looks at it.
        val watching = launch(Dispatchers.Unconfined) { screen.state.collect {} }
        screen.importResult(job)
        await("the refusal") { screen.state.value.result.limit == LibraryLimit.PERSONAL_BOOKS }
        watching.cancel()
        assertEquals(0, guest.database().learningItems().all().size)

        screen.importResult(job.copy(personalBookId = "5f0c2f0e-7a53-4a5e-9f0e-1d2c3b4a5968"))
        downloading.awaitEntered()
        downloading.release()
        await("the import ends") { runBlocking { guest.database().learningItems().all().isNotEmpty() } }
    }

    private companion object {
        const val TIMEOUT_SECONDS = 10L
        const val POLL_MILLIS = 5L
        const val AUDIO_BYTES = 10
    }
}
