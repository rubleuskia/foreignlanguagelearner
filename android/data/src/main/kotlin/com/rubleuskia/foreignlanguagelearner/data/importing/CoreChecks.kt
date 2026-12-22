package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestException
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.text.SwiftText
import java.util.Locale

/** Runs a `core` manifest, text or timing check and reports its failure as the import error the wizard shows. */
internal inline fun <T> importChecked(block: () -> T): T = try {
    block()
} catch (error: BookManifestException) {
    throw BookImportException(error.message ?: "Invalid book package.", error)
}

/** `BookManifestValidator.validatePath` as a predicate, for files a journal lists. */
internal fun isSafeRelativePath(
    path: String,
): Boolean = runCatching { BookManifestValidator.validatePath(path) }.isSuccess

/** The lowercase path extension, as the import compares it with the supported sets. */
internal fun pathExtension(path: String): String = SwiftText.pathExtension(path).lowercase(Locale.ROOT)
