package com.rubleuskia.foreignlanguagelearner.cloud

import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentException
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The person's books in the cloud: the list of "Books in the cloud", the deletion that frees the storage, and the
 * upload that a full storage refuses (`docs/CLOUD_BOOK_ALIGNMENT.md`, "Storage").
 */
class CloudStorageTest {
    @get:Rule val folder = TemporaryFolder()

    /** The cloud of one person: what [stored] holds counts against a storage of [LIMIT] bytes. */
    private class Cloud : CloudAlignmentRemote {
        val stored = ArrayList<CloudAlignmentJob>()
        val calls = ArrayList<String>()

        /** Jobs that wait for a worker or are being aligned. */
        val running = HashSet<String>()
        var usageFailure: Exception? = null

        override suspend fun jobs(): List<CloudAlignmentJob> = stored.toList()

        override suspend fun usage(): CloudAlignmentUsage {
            usageFailure?.let { throw it }
            return CloudAlignmentUsage(
                audioSeconds = CloudAlignmentUsage.Used(72_000, 3_600),
                jobsToday = CloudAlignmentUsage.Used(10, 1),
                storageBytes = CloudAlignmentUsage.Used(LIMIT, stored.sumOf { it.storedBytes ?: 0 }),
                hoursResetAt = 2_000_000_000,
            )
        }

        override suspend fun delete(id: String) {
            calls += "delete $id"
            if (id in running) {
                throw CloudAlignmentException(
                    CloudAlignmentClient.ALIGNMENT_IN_PROGRESS,
                    CloudAlignmentClient.DELETE_IN_PROGRESS,
                )
            }
            stored.removeAll { it.id == id }
        }

        override suspend fun create(title: String, language: String, sizeBytes: Long, sha256: String, key: String): CloudAlignmentJob {
            calls += "create $key"
            if (stored.sumOf { it.storedBytes ?: 0 } + sizeBytes > LIMIT) {
                throw CloudAlignmentException(CloudAlignmentClient.STORAGE_LIMIT_REACHED)
            }
            return book("new", title, sizeBytes, "awaiting_upload").also { stored += it }
        }

        override suspend fun status(id: String): CloudAlignmentJob = stored.first { it.id == id }

        override suspend fun upload(id: String, file: File): CloudAlignmentJob =
            stored.first { it.id == id }.copy(status = "uploaded")

        override suspend fun complete(id: String): CloudAlignmentJob = error("unused")

        override suspend fun start(id: String): CloudAlignmentJob = error("unused")

        override suspend fun download(id: String): File = error("unused")

        override suspend fun recognize(audioSha256: List<String>): CatalogBook? = null
    }

    private val cloud = Cloud().apply {
        stored += book("small", "Small", 1_000)
        stored += book("large", "Large", LIMIT - 1_000)
        stored += book("never-uploaded", "Empty", null)
    }

    @Test fun theBooksAreListedLargestFirstWithWhatIsUsedOfTheStorage() = runBlocking {
        val storage = CloudStorage(CloudAlignmentModel(cloud, folder.root, this))
        storage.load()
        val state = storage.state.value
        assertEquals(listOf("large", "small", "never-uploaded"), state.books.map { it.id })
        assertEquals(CloudAlignmentUsage.Used(LIMIT, LIMIT), state.usage)
        assertTrue(state.loaded)
        assertFalse(state.loading)
        assertNull(state.error)
    }

    @Test fun aDeletionRemovesTheBookAndFreesTheStorage() = runBlocking {
        val storage = CloudStorage(CloudAlignmentModel(cloud, folder.root, this))
        storage.load()
        storage.delete("large")
        val state = storage.state.value
        assertEquals(listOf("delete large"), cloud.calls)
        assertEquals(listOf("small", "never-uploaded"), state.books.map { it.id })
        assertEquals(1_000L, state.usage?.used)
        assertNull(state.deleting)
        assertNull(state.error)
    }

    @Test fun aBookThatIsBeingSynchronizedStaysWithTheReason() = runBlocking {
        cloud.running += "large"
        // The scope of a profile: a refused request fails nothing but itself.
        val profile = CoroutineScope(SupervisorJob())
        val storage = CloudStorage(CloudAlignmentModel(cloud, folder.root, profile))
        storage.load()
        storage.delete("large")
        profile.cancel()
        val state = storage.state.value
        assertEquals("A book that is being synchronized cannot be deleted yet.", state.error?.key)
        assertEquals(3, state.books.size)
        assertNull(state.deleting)
    }

    /** The list is worth showing without the line above it. */
    @Test fun theBooksAreListedWhenTheUsageDidNotLoad() = runBlocking {
        cloud.usageFailure = java.io.IOException("offline")
        val storage = CloudStorage(CloudAlignmentModel(cloud, folder.root, this))
        storage.load()
        assertEquals(3, storage.state.value.books.size)
        assertNull(storage.state.value.usage)
    }

    /** `403 STORAGE_LIMIT_REACHED` at create: the screen offers the books in the cloud, and the upload is repeated. */
    @Test fun aFullStorageRefusesTheUploadUntilABookIsDeleted() = runBlocking {
        val model = CloudAlignmentModel(cloud, folder.root, this)
        model.select(
            ImportSource.of(folder.newFile("a.mp3").apply { writeBytes(ByteArray(3_000) { 1 }) }),
            audio = true,
        ).join()
        model.select(ImportSource.of(folder.newFile("a.txt").apply { writeText("Ala ma kota") }), audio = false).join()
        model.upload().join()
        var state = model.state.value
        assertTrue(state.storageFull)
        assertEquals("Your cloud storage is full. Delete a book from the cloud to upload a new one.", state.error?.key)
        assertNull(state.draft.job)
        val key = state.draft.key

        model.deleteFromCloud("large")
        state = model.state.value
        assertFalse(state.storageFull)
        assertNull(state.error)
        // The files stay chosen and packed: the same request goes out again.
        assertTrue(state.canUpload)
        model.upload().join()
        assertEquals(listOf("create $key", "delete large", "create $key"), cloud.calls)
        assertEquals("new", model.state.value.draft.job?.id)
        assertNull(model.state.value.error)
    }

    /** The request of the wizard itself may be what holds the storage: its files stay and go out as a new request. */
    @Test fun deletingTheRequestOfTheWizardKeepsItsFilesAndTakesANewKey() = runBlocking {
        File(folder.root, "draft.json").writeText(
            """{"title":"Small","language":"pl","key":"old-key","audio":"a.mp3","text":"a.txt",""" +
                """"job":{"job_id":"small","title":"Small","language":"pl","status":"failed","progress":0}}""",
        )
        val model = CloudAlignmentModel(cloud, folder.root, this)
        model.refresh()
        assertEquals(3, model.state.value.jobs.size)
        model.deleteFromCloud("small")
        val draft = model.state.value.draft
        assertNull(draft.job)
        assertNotEquals("old-key", draft.key)
        assertEquals("a.mp3", draft.audio)
        assertEquals(listOf("large", "never-uploaded"), model.state.value.jobs.map { it.id }.sorted())
        // The draft on disk no longer names the deleted request.
        val reopened = CloudAlignmentModel(cloud, folder.root, this)
        assertNull(reopened.state.value.draft.job)
        assertEquals(draft.key, reopened.state.value.draft.key)
    }

    private companion object {
        const val LIMIT = 10_000L

        fun book(id: String, title: String, bytes: Long?, status: String = "succeeded") =
            CloudAlignmentJob(
                jobId = id,
                title = title,
                language = "pl",
                status = status,
                progress = 0,
                storedBytes = bytes,
            )
    }
}
