package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The file work of an import or an update, off the main thread. A failure of the file system names internal paths and
 * system codes, so the user gets a reason to act on instead; the original stays the cause for the log.
 */
internal suspend fun <T> withImportFiles(body: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.IO) {
    try {
        body()
    } catch (error: IOException) {
        throw BookImportException(
            "The files could not be read or saved. Check the free space on the device and choose the files again.",
            error,
        )
    }
}
