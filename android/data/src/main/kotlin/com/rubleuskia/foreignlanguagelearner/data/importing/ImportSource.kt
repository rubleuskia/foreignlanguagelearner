package com.rubleuskia.foreignlanguagelearner.data.importing

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale

/**
 * A file the user picked: a document from the Storage Access Framework or, in tests and fixtures, a local file.
 * Only the display name, the size (when the provider reports one) and a fresh input stream are needed.
 */
class ImportSource(val displayName: String, val size: Long?, private val opener: () -> InputStream) {
    val extension: String get() = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val nameWithoutExtension: String get() = displayName.substringBeforeLast('.')

    @Throws(BookImportException::class)
    fun open(): InputStream = try {
        opener()
    } catch (error: FileNotFoundException) {
        throw BookImportException(UNREADABLE, error)
    } catch (error: SecurityException) {
        // A provider takes the permission back together with the deleted document.
        throw BookImportException(UNREADABLE, error)
    }

    companion object {
        private const val UNREADABLE = "Could not open selected file."

        fun of(file: File): ImportSource = ImportSource(file.name, file.length()) { file.inputStream() }

        /** Reads the display name and size of a `content://` or `file://` document. */
        fun of(resolver: ContentResolver, uri: Uri): ImportSource {
            var name: String? = null
            var size: Long? = null
            if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIndex >= 0) name = cursor.getString(nameIndex)
                        if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                    }
                }
            }
            if (uri.scheme == ContentResolver.SCHEME_FILE) {
                uri.path?.let(::File)?.let { return of(it) }
            }
            return ImportSource(name ?: uri.lastPathSegment ?: "file", size) {
                resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
            }
        }
    }
}
