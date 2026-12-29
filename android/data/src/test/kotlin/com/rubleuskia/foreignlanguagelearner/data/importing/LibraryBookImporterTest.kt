package com.rubleuskia.foreignlanguagelearner.data.importing

import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceUpdateService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LibraryBookImporterTest {
    @get:Rule val folder = TemporaryFolder()

    private val database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
    private val paths by lazy { guestPaths(folder.root) }
    private val probe = FakeMediaProbe()
    private val importer by lazy {
        LibraryBookImporter(
            database,
            paths,
            BookImportService(paths, probe, availableBytes = { Long.MAX_VALUE / 2 }),
            MediaImportService(paths, probe),
            BookResourceUpdateService(database, paths),
            CoroutineScope(SupervisorJob()),
        )
    }

    @After fun close() = database.close()

    /** The catalog shortens chapter names; the package refuses changed titles, so it keeps its own. */
    @Test fun aCatalogBookHasShortChapterNamesAndItsPackageKeepsTheTitles() = runBlocking<Unit> {
        val titles = listOf("01. Bolesław Prus, Antek, Rozdział pierwszy", "02. Bolesław Prus, Antek, Rozdział drugi")
        val manifest = """
            {"format":"foreign-language-learner.book","schemaVersion":1,"title":"Antek","sourceLanguage":"pl",
             "transcript":"book.txt","tracks":[
               {"id":"one","title":"${titles[0]}","audio":"audio/1.mp3","alignmentStatus":"untimed"},
               {"id":"two","title":"${titles[1]}","audio":"audio/2.mp3","alignmentStatus":"untimed"}]}
        """.trimIndent()
        val archive = zip(
            folder.newFile("antek.zip"),
            mapOf(
                "manifest.json" to manifest.toByteArray(),
                "book.txt" to "Antek urodził się we wsi nad Wisłą.".toByteArray(),
                "audio/1.mp3" to ByteArray(2048) { 1 },
                "audio/2.mp3" to ByteArray(2048) { 1 },
            ),
        )
        val book = PackagedBook("antek", "Antek", "Bolesław Prus", "pl", coverName = null)
        val item = importer.importPackage(archive, book).item
        assertEquals(listOf("Rozdział pierwszy", "Rozdział drugi"), item.tracks.map { it.title })
        val kept = BookManifestValidator.decode(File(paths.bookDirectory(item.id), "manifest.json").readBytes())
        assertEquals(titles, kept.tracks.map { it.title })
    }
}
