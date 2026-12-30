package com.rubleuskia.foreignlanguagelearner.catalog

import android.graphics.Bitmap
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.importing.PackagedBook
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A package of the catalog becomes a book with the cover of its list and short chapter names. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CatalogPackageImportTest {
    @get:Rule val folder = TemporaryFolder()

    private val profile by lazy { MemoryProfile(folder.newFolder("profile")) }
    private val picture = ByteArrayOutputStream().also {
        Bitmap.createBitmap(36, 51, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun add(id: String, cover: suspend () -> ByteArray?): LearningItemEntity {
        val archive = File(folder.root, "$id.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for (name in listOf("01. Prus, Lalka, Tom I.mp3", "02. Prus, Lalka, Tom II.mp3")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(name.toByteArray())
            }
            // A package always has its text: the library tells its books apart by it.
            zip.putNextEntry(ZipEntry("lalka.txt"))
            zip.write("W początkach roku 1878 polityczny świat zajmował się pokojem san-stefańskim.".toByteArray())
        }
        val book = PackagedBook(id, "Lalka", "Prus", "pl", coverName = "cover-lalka", cover = cover)
        return runBlocking { profile.importer().importPackage(archive, book).item }
    }

    @Test
    fun theDownloadedCoverIsStoredWithTheBook() {
        val item = add("lalka") { picture }
        val stored = checkNotNull(item.coverFilename)
        assertTrue(File(profile.paths.bookDirectory(item.id), stored).length() > 0)
        assertEquals(listOf("Tom I", "Tom II"), item.tracks.map { it.title })
    }

    @Test
    fun aBookWithoutAPictureIsStillAdded() {
        assertEquals("", add("offline") { null }.coverFilename.orEmpty())
        val damaged = add("damaged") { "<html>".toByteArray() }
        assertEquals("", damaged.coverFilename.orEmpty())
        assertEquals("an unknown bundled cover falls back to the common one", "cover-books", damaged.bundledCoverName)
    }
}
