package com.rubleuskia.foreignlanguagelearner.data.library

import java.text.Normalizer
import java.util.Locale

/**
 * Relative paths inside a book folder or archive (`BookManifestValidator.validatePath` and
 * `normalizedCollisionKey` on iOS).
 * TODO(phase1): replace with the manifest validator from `core` once phase 1 lands.
 */
object BookPaths {
    private const val SPACE = 0x20
    private const val DELETE = 0x7f
    private val driveLetter = Regex("^[A-Za-z]:")

    /** Why [validate] rejects a path, or null when it is safe. */
    @Suppress("ReturnCount")
    fun problem(path: String): String? {
        if (path.isEmpty() || path.startsWith("/") || '\\' in path || '\u0000' in path) return "Unsafe archive path: $path"
        if (path.any { it.code < SPACE || it.code == DELETE }) return "Archive paths cannot contain control characters."
        val components = path.split("/")
        if (components.any { it.isEmpty() || it == "." || it == ".." }) return "Unsafe archive path: $path"
        if (driveLetter.containsMatchIn(components.first())) return "Windows drive paths are not allowed."
        return null
    }

    fun isSafeRelativePath(path: String): Boolean = problem(path) == null

    @Throws(BookImportException::class)
    fun validate(path: String, extensions: Set<String>? = null) {
        problem(path)?.let { throw BookImportException(it) }
        if (extensions != null && extension(path) !in extensions) {
            throw BookImportException(
                "Unsupported file type: $path",
            )
        }
    }

    /** NFC + case folding: two paths with the same key would collide on a case-insensitive file system. */
    fun collisionKey(path: String): String = Normalizer.normalize(path, Normalizer.Form.NFC).lowercase(Locale.ROOT)

    fun extension(path: String): String = path.substringAfterLast(
        '/',
    ).substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun nameWithoutExtension(path: String): String = path.substringAfterLast('/').substringBeforeLast('.')
}

/** An import the user can fix by choosing other files; the message is shown as is (`BookImportService.ImportError`). */
class BookImportException(message: String, cause: Throwable? = null) : Exception(message, cause)
