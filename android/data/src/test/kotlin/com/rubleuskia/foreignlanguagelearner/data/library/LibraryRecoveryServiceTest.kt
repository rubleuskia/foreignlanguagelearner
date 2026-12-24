package com.rubleuskia.foreignlanguagelearner.data.library

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.FakeMediaProbe
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class LibraryRecoveryServiceTest {
    @get:Rule val folder = TemporaryFolder()
    private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val paths by lazy {
        LibraryPaths(
            ProfileStorage(ProfileStorage.Roots(folder.newFolder("files"), folder.newFolder("caches"))),
            AccountProfile.GUEST_ID,
        )
    }
    private val transactions by lazy { LibraryFileTransactionService(paths) }
    private val recovery by lazy { LibraryRecoveryService(database, paths, transactions) }

    @After fun close() = database.close()

    private fun item(id: UUID = UUID.randomUUID(), tracks: List<LearningTrack> = emptyList()) = LearningItemEntity(
        id = id,
        title = "Book",
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "transcript.txt",
        duration = 0.0,
        tracks = tracks,
    )

    private fun book(id: UUID, vararg names: String): File {
        val directory = paths.bookDirectory(id)
        for (name in names) File(directory, name).apply { parentFile!!.mkdirs() }.writeText(name)
        return directory
    }

    @Test fun deleteRollsBackWhenTheRecordSurvivedAndCompletesWhenItDidNot() = runTest {
        val kept = item()
        database.learningItems().upsert(kept)
        book(kept.id, "transcript.txt")
        val keptTransaction = transactions.beginDelete(kept.id)
        assertFalse(paths.bookDirectory(kept.id).exists())
        assertTrue(paths.trashDirectory(keptTransaction.transactionID).exists())
        assertTrue(paths.deleteJournal(keptTransaction.transactionID).exists())

        val gone = item()
        book(gone.id, "transcript.txt")
        val goneTransaction = transactions.beginDelete(gone.id)

        recovery.recover()

        assertEquals("transcript.txt", File(paths.bookDirectory(kept.id), "transcript.txt").readText())
        assertFalse(paths.trashDirectory(keptTransaction.transactionID).exists())
        assertFalse(paths.deleteJournal(keptTransaction.transactionID).exists())
        assertFalse(paths.bookDirectory(gone.id).exists())
        assertFalse(paths.trashDirectory(goneTransaction.transactionID).exists())
        assertFalse(paths.deleteJournal(goneTransaction.transactionID).exists())
    }

    @Test fun importKeepsTheBookOfARecordAndDropsTheBookOfAMissingOne() = runTest {
        val committed = item()
        database.learningItems().upsert(committed)
        book(committed.id, "transcript.txt")
        val committedTransaction = UUID.randomUUID()
        File(paths.staging(committedTransaction), "source.zip").apply { parentFile!!.mkdirs() }.writeText("zip")
        JournalFiles.write(
            paths.importJournal(committedTransaction),
            ImportJournal(committedTransaction, committed.id, ImportJournal.State.PREPARED),
        )

        val abandoned = item()
        book(abandoned.id, "transcript.txt")
        val abandonedTransaction = UUID.randomUUID()
        JournalFiles.write(
            paths.importJournal(abandonedTransaction),
            ImportJournal(abandonedTransaction, abandoned.id, ImportJournal.State.PREPARED),
        )

        // A file that is not a journal of its own name is left alone.
        val stray = File(paths.importJournals, "${UUID.randomUUID().toString().uppercase()}.json")
        JournalFiles.write(stray, ImportJournal(UUID.randomUUID(), abandoned.id, ImportJournal.State.COMMITTED))

        recovery.recover()

        assertTrue(paths.bookDirectory(committed.id).exists())
        assertFalse(paths.staging(committedTransaction).exists())
        assertFalse(paths.importJournal(committedTransaction).exists())
        assertFalse(paths.bookDirectory(abandoned.id).exists())
        assertFalse(paths.importJournal(abandonedTransaction).exists())
        assertTrue(stray.exists())
    }

    @Test fun importOfARecordWithoutFilesIsReportedNotRepaired() = runTest {
        val broken = item()
        database.learningItems().upsert(broken)
        val transaction = UUID.randomUUID()
        JournalFiles.write(
            paths.importJournal(transaction),
            ImportJournal(transaction, broken.id, ImportJournal.State.PREPARED),
        )
        val error = runCatching { recovery.recover() }.exceptionOrNull()
        assertTrue(error is LibraryRecoveryService.LibraryRecoveryException)
        assertTrue(paths.importJournal(transaction).exists())
    }

    @Test fun resourceUpdateKeepsAReferencedGenerationAndRemovesAnUnreferencedOne() = runTest {
        val applied = UUID.randomUUID()
        val appliedJournal = BookResourceJournal(
            id = applied,
            itemID = UUID.randomUUID(),
            obsoleteFiles = listOf("audio/old.mp3", "transcript.txt"),
        )
        val track = LearningTrack(
            id = "t1",
            title = "One",
            mediaFilename = "${appliedJournal.prefix}/audio/t1.mp3",
            duration = 1.0,
        )
        val appliedItem = item(appliedJournal.itemID, listOf(track))
        database.learningItems().upsert(appliedItem)
        book(appliedItem.id, "transcript.txt", "audio/old.mp3", "${appliedJournal.prefix}/audio/t1.mp3")
        JournalFiles.write(paths.resourceJournal(applied), appliedJournal)

        val staged = UUID.randomUUID()
        val stagedJournal = BookResourceJournal(id = staged, itemID = UUID.randomUUID(), stagingID = UUID.randomUUID())
        val stagedItem = item(stagedJournal.itemID)
        database.learningItems().upsert(stagedItem)
        book(stagedItem.id, "transcript.txt", "${stagedJournal.prefix}/audio/t1.mp3")
        File(paths.staging(stagedJournal.stagingID!!), "book/x").apply { parentFile!!.mkdirs() }.writeText("x")
        JournalFiles.write(paths.resourceJournal(staged), stagedJournal)

        recovery.recover()

        val appliedDirectory = paths.bookDirectory(appliedItem.id)
        assertTrue(File(appliedDirectory, "${appliedJournal.prefix}/audio/t1.mp3").exists())
        assertFalse(File(appliedDirectory, "audio/old.mp3").exists())
        assertTrue("a still referenced obsolete file stays", File(appliedDirectory, "transcript.txt").exists())
        assertFalse(paths.resourceJournal(applied).exists())

        val stagedDirectory = paths.bookDirectory(stagedItem.id)
        assertTrue(File(stagedDirectory, "transcript.txt").exists())
        assertFalse(stagedJournal.directory(paths).exists())
        assertFalse(paths.staging(stagedJournal.stagingID!!).exists())
        assertFalse(paths.resourceJournal(staged).exists())
    }

    @Test fun stagingLeftByAnInterruptedImportIsRemovedWhileARunningImportKeepsItsFiles() = runTest {
        File(paths.staging(UUID.randomUUID()), "source.zip").apply { parentFile!!.mkdirs() }.writeText("zip")
        File(paths.importStaging, "external-1.txt").writeText("copy")
        val running = BookImportService(paths, FakeMediaProbe())
            .previewFiles(null, ImportSource.of(folder.newFile("story.txt").apply { writeText("Raz dwa") }))

        recovery.recover()

        assertEquals(listOf(paths.staging(running.id)), paths.importStaging.listFiles().orEmpty().toList())
    }

    @Test fun journalsAreUppercaseUuidJsonFiles() {
        val transaction = LibraryDeleteTransaction(
            UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e"),
            UUID.randomUUID(),
        )
        JournalFiles.write(paths.deleteJournal(transaction.transactionID), transaction)
        val file = paths.deleteJournal(transaction.transactionID)
        assertEquals("0F8FAD5B-D9CB-469F-A165-70867728950E.json", file.name)
        assertTrue(file.readText().contains("\"transactionID\": \"0F8FAD5B-D9CB-469F-A165-70867728950E\""))
        assertEquals(transaction, JournalFiles.read<LibraryDeleteTransaction>(file))
    }
}
