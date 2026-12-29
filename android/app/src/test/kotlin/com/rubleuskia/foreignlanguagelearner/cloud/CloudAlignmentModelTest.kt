package com.rubleuskia.foreignlanguagelearner.cloud

import com.rubleuskia.foreignlanguagelearner.catalog.alignmentJob
import com.rubleuskia.foreignlanguagelearner.catalog.catalogBook
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.Sha256
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentException
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentUsage
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimitException
import kotlinx.coroutines.runBlocking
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** `CloudAlignmentTests.testDraftAndRemoteStatusSurviveModelRecreation` and the wizard steps over a fake API. */
class CloudAlignmentModelTest {
    @get:Rule val folder = TemporaryFolder()

    private open class FakeRemote : CloudAlignmentRemote {
        val calls = ArrayList<String>()
        var created: CloudAlignmentJob = alignmentJob("job-1", "awaiting_upload")
        var statuses = ArrayDeque<CloudAlignmentJob>()
        var uploaded: File? = null
        var list: List<CloudAlignmentJob> = emptyList()

        override suspend fun jobs(): List<CloudAlignmentJob> = list.also { calls += "jobs" }

        override suspend fun status(id: String): CloudAlignmentJob {
            calls += "status $id"
            return statuses.removeFirstOrNull() ?: created
        }

        override suspend fun create(title: String, language: String, sizeBytes: Long, sha256: String, key: String): CloudAlignmentJob {
            calls += "create $title $language $sizeBytes ${sha256.length} $key"
            return created
        }

        override suspend fun upload(id: String, file: File): CloudAlignmentJob {
            calls += "upload $id ${file.name}"
            uploaded = file
            return alignmentJob(id, "uploaded")
        }

        override suspend fun complete(id: String): CloudAlignmentJob = alignmentJob(
            id,
            "uploaded",
        ).also { calls += "complete $id" }

        override suspend fun start(id: String): CloudAlignmentJob = alignmentJob(
            id,
            "queued",
        ).also { calls += "start $id" }

        override suspend fun download(id: String): File = folder().apply { writeText(id) }

        /** The catalog book of each set of audio digests; a set it does not know is no catalog book. */
        var catalog: Map<List<String>, CatalogBook> = emptyMap()
        var recognitionFailure: Exception? = null
        val asked = ArrayList<List<String>>()

        override suspend fun recognize(audioSha256: List<String>): CatalogBook? {
            asked += audioSha256
            recognitionFailure?.let { throw it }
            return catalog[audioSha256]
        }

        override suspend fun usage(): CloudAlignmentUsage = error("unused")

        override suspend fun delete(id: String) {
            calls += "delete $id"
        }

        private fun folder(): File = File.createTempFile("result", ".zip")
    }

    private suspend fun CloudAlignmentModel.choose(audio: File, text: File? = null) {
        select(ImportSource.of(audio), audio = true).join()
        if (text != null) select(ImportSource.of(text), audio = false).join()
    }

    /** The provider's recording of a prepared catalog book is not packed or sent: the wizard names the book instead. */
    @Test fun audioThatIsACatalogBookIsNotUploaded() = runBlocking {
        val remote = FakeRemote().apply { catalog = mapOf(listOf(ABC_SHA256) to catalogBook("lalka")) }
        val model = CloudAlignmentModel(remote, folder.root, this)
        model.choose(
            folder.newFile("lalka.mp3").apply { writeText("abc") },
            folder.newFile("Lalka.txt").apply { writeText("Ala ma kota") },
        )
        // Asked once, with the digest of the file as it was chosen, when the audio was chosen: the text is not needed.
        assertEquals(listOf(listOf(ABC_SHA256)), remote.asked)
        val state = model.state.value
        assertEquals("lalka", state.draft.catalogBook?.id)
        assertFalse(state.canUpload)
        assertFalse(state.locked)
        assertNull(state.error)

        model.upload().join()
        assertEquals(emptyList<String>(), remote.calls)
        assertNull(model.state.value.draft.packageSHA256)
        assertFalse(File(folder.root, "input.zip").exists())
        // The answer belongs to the draft: after a restart the same files are neither sent nor asked about again.
        val reopened = CloudAlignmentModel(remote, folder.root, this)
        assertEquals("lalka", reopened.state.value.draft.catalogBook?.id)
        assertFalse(reopened.state.value.canUpload)
        assertEquals(1, remote.asked.size)
    }

    /** Offline or refused, the question stops nobody: the server checks the files that arrive. */
    @Test fun anUnansweredRecognitionLetsTheUploadGoOn() = runBlocking {
        val failures = listOf(IOException("offline"), CloudAlignmentException("HTTP_503"), IllegalStateException("x"))
        for (failure in failures) {
            val remote = FakeRemote().apply { recognitionFailure = failure }
            val directory = folder.newFolder()
            val model = CloudAlignmentModel(remote, directory, this)
            model.choose(
                File(directory, "lalka.mp3").apply { writeText("abc") },
                File(directory, "Lalka.txt").apply { writeText("Ala ma kota") },
            )
            assertEquals(1, remote.asked.size)
            assertNull(model.state.value.draft.catalogBook)
            assertNull(model.state.value.error)
            assertTrue(model.state.value.canUpload)

            model.upload().join()
            assertEquals("uploaded", model.state.value.draft.job?.status)
            assertEquals(3, remote.calls.size)
            // The same files are not asked about twice.
            assertEquals(1, remote.asked.size)
        }
    }

    @Test fun otherAudioIsAskedAboutAgain() = runBlocking {
        val remote = FakeRemote().apply { catalog = mapOf(listOf(ABC_SHA256) to catalogBook("lalka")) }
        val model = CloudAlignmentModel(remote, folder.root, this)
        model.choose(folder.newFile("lalka.mp3").apply { writeText("abc") })
        assertEquals("lalka", model.state.value.draft.catalogBook?.id)
        // The text changes nothing about the audio.
        val text = folder.newFile("Lalka.txt").apply { writeText("Ala ma kota") }
        model.select(ImportSource.of(text), audio = false).join()
        assertEquals(1, remote.asked.size)
        assertEquals("lalka", model.state.value.draft.catalogBook?.id)

        // Another recording, here a ZIP of two tracks: asked again with a digest for each track, and it may be sent.
        val own = folder.newFile("own.zip")
        ZipOutputStream(own.outputStream()).use { zip ->
            for (name in listOf("2.mp3", "1.mp3")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(name.toByteArray())
                zip.closeEntry()
            }
        }
        model.choose(own)
        assertEquals(2, remote.asked.size)
        assertEquals(listOf("1.mp3", "2.mp3").map { Sha256.hex(it) }, remote.asked.last())
        assertNull(model.state.value.draft.catalogBook)
        assertTrue(model.state.value.canUpload)

        // And the catalog book again.
        model.choose(folder.newFile("again.mp3").apply { writeText("abc") })
        assertEquals(3, remote.asked.size)
        assertEquals("lalka", model.state.value.draft.catalogBook?.id)
        assertFalse(model.state.value.canUpload)
    }

    @Test fun draftAndRemoteStatusSurviveModelRecreation() = runBlocking {
        val model = CloudAlignmentModel(FakeRemote(), folder.root, this)
        model.setTitle("Book").join()
        val first = model.state.value.draft
        // The staged files and the job of an earlier session, as `save()` leaves them on disk.
        val json = File(folder.root, "draft.json")
        json.writeText(
            json.readText().replace(
                "\"title\":\"Book\"",
                "\"title\":\"Book\",\"audio\":\"saved.mp3\",\"text\":\"saved.txt\"," +
                    "\"job\":{\"job_id\":\"saved-id\",\"title\":\"Book\",\"language\":\"en\"," +
                    "\"status\":\"aligning\",\"progress\":35,\"error_code\":null}",
            ),
        )
        val restored = CloudAlignmentModel(FakeRemote(), folder.root, this)
        assertEquals("aligning", restored.state.value.draft.job?.status)
        assertEquals("saved.mp3", restored.state.value.draft.audio)
        assertEquals(first.key, restored.state.value.draft.key)
        assertTrue(restored.state.value.locked)
        assertNull(restored.state.value.error)
    }

    @Test fun selectingFilesStagesThemAndTheTitleFollowsTheTextName() = runBlocking {
        val model = CloudAlignmentModel(FakeRemote(), folder.root, this)
        val audio = folder.newFile("Chapter 1.mp3").apply { writeBytes(ByteArray(10) { 1 }) }
        val text = folder.newFile("Lalka.txt").apply { writeText("Ala ma kota") }
        model.select(ImportSource.of(audio), audio = true).join()
        model.select(ImportSource.of(text), audio = false).join()
        val draft = model.state.value.draft
        assertEquals("Chapter 1.mp3", draft.audioName)
        assertEquals("Lalka.txt", draft.textName)
        assertEquals("Lalka", draft.title)
        assertTrue(File(folder.root, draft.audio!!).isFile)
        assertTrue(File(folder.root, draft.text!!).isFile)
        assertTrue(model.state.value.canUpload)
        assertFalse(model.state.value.locked)
        // A second audio replaces the first staged file.
        val other = folder.newFile("Chapter 2.wav").apply { writeBytes(ByteArray(10) { 2 }) }
        model.select(ImportSource.of(other), audio = true).join()
        assertFalse(File(folder.root, draft.audio!!).exists())
        assertTrue(File(folder.root, model.state.value.draft.audio!!).isFile)
        val rejected = folder.newFile("notes.pdf").apply { writeText("x") }
        model.select(ImportSource.of(rejected), audio = false).join()
        assertEquals(LocalizableMessage("Choose UTF-8 TXT or EPUB."), model.state.value.error)
        assertEquals("Lalka.txt", model.state.value.draft.textName)
    }

    /** R3-PAR-06: the file may also be replaced after the app was closed and opened again. */
    @Test fun theTitleFollowsTheTextFileUntilItIsTyped() = runBlocking {
        val first = folder.newFile("Alpha.txt").apply { writeText("A long book") }
        val second = folder.newFile("Beta.txt").apply { writeText("A long book") }
        val drafts = folder.newFolder("draft")
        CloudAlignmentModel(FakeRemote(), drafts, this).select(ImportSource.of(first), audio = false).join()
        val reopened = CloudAlignmentModel(FakeRemote(), drafts, this)

        reopened.select(ImportSource.of(second), audio = false).join()
        assertEquals("Beta", reopened.state.value.draft.title)

        reopened.setTitle("My own title").join()
        reopened.select(ImportSource.of(first), audio = false).join()
        assertEquals("My own title", reopened.state.value.draft.title)
    }

    /** The draft is refused before the upload: without Premium, and with the month's hours used up. */
    @Test fun missingPremiumAndUsedUpHoursOpenTheLimitsInsteadOfAnError() = runBlocking {
        for (limit in listOf(LibraryLimit.PREMIUM_REQUIRED, LibraryLimit.ALIGNMENT_HOURS)) {
            val remote = object : FakeRemote() {
                override suspend fun create(
                    title: String,
                    language: String,
                    sizeBytes: Long,
                    sha256: String,
                    key: String,
                ): CloudAlignmentJob = throw LibraryLimitException(limit)
            }
            val directory = folder.newFolder(limit.name)
            val model = CloudAlignmentModel(remote, directory, this)
            model.select(
                ImportSource.of(File(directory, "Lalka.mp3").apply { writeBytes(ByteArray(10) { 1 }) }),
                audio = true,
            ).join()
            model.select(
                ImportSource.of(File(directory, "Lalka.txt").apply { writeText("Ala ma kota") }),
                audio = false,
            ).join()
            model.upload().join()
            assertEquals(limit, model.state.value.limit)
            assertNull(model.state.value.error)
            assertFalse(model.state.value.working)
            assertEquals(emptyList<String>(), remote.calls)
            assertNull(model.state.value.draft.job)
        }
    }

    /** Premium may end between the upload and "Generate alignment": the start is refused the same way. */
    @Test fun aStartWithoutPremiumOpensTheLimits() = runBlocking {
        val remote = object : FakeRemote() {
            override suspend fun start(id: String): CloudAlignmentJob = throw LibraryLimitException(
                LibraryLimit.PREMIUM_REQUIRED,
            )
        }
        File(folder.root, "draft.json").writeText(
            """{"title":"Book","language":"pl","key":"k",""" +
                """"job":{"job_id":"job-9","title":"Book","language":"pl","status":"uploaded","progress":0}}""",
        )
        val model = CloudAlignmentModel(remote, folder.root, this)
        model.start().join()
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, model.state.value.limit)
        assertNull(model.state.value.error)
        assertEquals("uploaded", model.state.value.draft.job?.status)
    }

    @Test fun uploadBuildsThePackageOnceCreatesTheRequestOnceAndUploadsWhileAwaitingUpload() = runBlocking {
        val remote = FakeRemote()
        val model = CloudAlignmentModel(remote, folder.root, this)
        model.select(
            ImportSource.of(folder.newFile("a.mp3").apply { writeBytes(ByteArray(10) { 1 }) }),
            audio = true,
        ).join()
        model.select(
            ImportSource.of(folder.newFile("book.txt").apply { writeText("Ala ma kota") }),
            audio = false,
        ).join()
        model.setLanguage("en").join()
        remote.statuses.addLast(alignmentJob("job-1", "awaiting_upload"))
        model.upload().join()
        val draft = model.state.value.draft
        assertNotNull(draft.packageBytes)
        assertEquals(64, draft.packageSHA256?.length)
        assertEquals("uploaded", draft.job?.status)
        assertTrue(model.state.value.locked)
        assertEquals(
            listOf("create book en ${draft.packageBytes} 64 ${draft.key}", "status job-1", "upload job-1 input.zip"),
            remote.calls,
        )
        assertEquals(File(folder.root, "input.zip"), remote.uploaded)
        // A retry after the upload keeps the package and the request: only the status is asked.
        remote.calls.clear()
        remote.statuses.addLast(alignmentJob("job-1", "uploaded"))
        model.upload().join()
        assertEquals(listOf("status job-1"), remote.calls)
        model.start().join()
        assertEquals("queued", model.state.value.draft.job?.status)
        assertNull(model.state.value.error)
    }

    @Test fun refreshCompletesAPutThatFinishedBeforeAKillAndListsTheJobs() = runBlocking {
        val remote = FakeRemote()
        val model = CloudAlignmentModel(remote, folder.root, this)
        File(folder.root, "draft.json").writeText(
            """{"title":"Book","language":"pl","key":"k",""" +
                """"job":{"job_id":"job-9","title":"Book","language":"pl","status":"awaiting_upload","progress":0}}""",
        )
        val restored = CloudAlignmentModel(remote, folder.root, this)
        remote.statuses.addLast(alignmentJob("job-9", "awaiting_upload"))
        remote.list = listOf(alignmentJob("job-9", "uploaded"), alignmentJob("job-2", "failed"))
        restored.refresh()
        assertEquals(listOf("status job-9", "complete job-9", "jobs"), remote.calls)
        assertEquals("uploaded", restored.state.value.draft.job?.status)
        assertEquals(listOf("job-9", "job-2"), restored.state.value.jobs.map { it.id })
        assertNull(restored.state.value.statusError)
        assertNotNull(model)
    }

    @Test fun resetClearsTheDraftAndItsFiles() = runBlocking {
        val model = CloudAlignmentModel(FakeRemote(), folder.root, this)
        model.select(
            ImportSource.of(folder.newFile("a.mp3").apply { writeBytes(ByteArray(10) { 1 }) }),
            audio = true,
        ).join()
        val staged = model.state.value.draft.audio!!
        val key = model.state.value.draft.key
        checkNotNull(model.reset()).join()
        assertNull(model.state.value.draft.audio)
        assertFalse(File(folder.root, staged).exists())
        assertTrue(key != model.state.value.draft.key)
        assertEquals("", CloudAlignmentModel(FakeRemote(), folder.root, this).state.value.draft.title)
    }

    private companion object {
        const val ABC_SHA256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
