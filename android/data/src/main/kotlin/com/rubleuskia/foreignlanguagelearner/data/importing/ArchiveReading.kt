package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryFileTransactionService
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32
import kotlin.coroutines.coroutineContext

private const val ARCHIVE_BUFFER_SIZE = 64 * 1024

/** A regular file entry: neither a directory nor a symbolic link. */
internal val ZipArchiveEntry.isFile: Boolean get() = !isDirectory && !isUnixSymlink

internal fun openArchive(file: File): ZipFile = try {
    ZipFile.builder().setFile(file).get()
} catch (error: IOException) {
    throw BookImportException("The file is not a ZIP archive.", error)
}

internal fun extractData(archive: ZipFile, entry: ZipArchiveEntry, maximumBytes: Long): ByteArray {
    if (!entry.isFile || entry.size > maximumBytes) {
        throw BookImportException(LocalizableMessage("Archive entry exceeds its size limit: %@", entry.name))
    }
    val output = ByteArrayOutputStream()
    val checksum = CRC32()
    archive.getInputStream(
        entry,
    ).use { input -> copyChecked(input, entry, maximumBytes, checksum) { output.write(it, 0, it.size) } }
    if (checksum.value != entry.crc) throw BookImportException(LocalizableMessage("CRC mismatch for %@.", entry.name))
    return output.toByteArray()
}

/** Streams an entry through [sink] in 64 KiB chunks, counting and checksumming; stops past [maximumBytes]. */
internal inline fun copyChecked(
    input: InputStream,
    entry: ZipArchiveEntry,
    maximumBytes: Long,
    checksum: CRC32,
    sink: (ByteArray) -> Unit,
): Long {
    val buffer = ByteArray(ARCHIVE_BUFFER_SIZE)
    var count = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        count += read
        if (count > maximumBytes) {
            throw BookImportException(
                LocalizableMessage("Decoded entry exceeds its size limit: %@", entry.name),
            )
        }
        checksum.update(buffer, 0, read)
        sink(if (read == buffer.size) buffer else buffer.copyOf(read))
    }
    return count
}

/** Copies the picked file, stopping past [maximumBytes]. */
internal suspend fun copyStreamed(source: ImportSource, destination: File, maximumBytes: Long) {
    destination.parentFile?.let(LibraryFileTransactionService::createDirectory)
    val size = source.size
    if (size != null && size > maximumBytes) throw BookImportException("Selected file exceeds its size limit.")
    var count = 0L
    val buffer = ByteArray(ARCHIVE_BUFFER_SIZE)
    source.open().use { input ->
        destination.outputStream().use { output ->
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                count += read
                if (count > maximumBytes) throw BookImportException("Selected file exceeds its size limit.")
                output.write(buffer, 0, read)
            }
        }
    }
}
