package com.rubleuskia.foreignlanguagelearner.core.book

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.Sha256

/** One ZIP entry as the archive lists it, independent of the ZIP library used to read it. */
data class BookArchiveEntry(val path: String, val type: Type, val uncompressedSize: Long) {
    enum class Type { FILE, DIRECTORY, SYMLINK }
}

class BookImportException(override val text: LocalizableMessage, cause: Throwable? = null) :
    Exception(text.toString(), cause),
    LocalizableFailure {
    constructor(key: String, cause: Throwable? = null) : this(LocalizableMessage(key), cause)
}

/**
 * The checks `BookImportService` runs on an archive listing before anything is extracted: safe paths,
 * no symlinks, no case/NFC collisions, no file that is also a directory, and the 8 GiB extracted total.
 */
object BookArchiveValidation {
    fun validateEntries(entries: List<BookArchiveEntry>, limits: BookImportLimits = BookImportLimits.standard) {
        val keys = HashSet<String>()
        val fileKeys = HashSet<String>()
        val directoryKeys = HashSet<String>()
        var total = 0L
        for (entry in entries) {
            val checkedPath = if (entry.type == BookArchiveEntry.Type.DIRECTORY && entry.path.endsWith("/")) {
                entry.path.dropLast(1)
            } else {
                entry.path
            }
            try {
                BookManifestValidator.validatePath(checkedPath)
            } catch (error: BookManifestException) {
                throw BookImportException(error.text, error)
            }
            if (entry.type == BookArchiveEntry.Type.SYMLINK) {
                throw BookImportException(
                    "Symbolic links are not allowed in book archives.",
                )
            }
            val key = BookManifestValidator.normalizedCollisionKey(checkedPath)
            if (!keys.add(key)) throw BookImportException("Archive contains duplicate or case/NFC-colliding paths.")
            val sum = total + entry.uncompressedSize
            if (entry.uncompressedSize < 0 || sum < total || sum > limits.maximumExtractedBytes) {
                throw BookImportException("Extracted ZIP content exceeds 8 GiB.")
            }
            total = sum
            if (entry.type == BookArchiveEntry.Type.DIRECTORY) directoryKeys.add(key) else fileKeys.add(key)
        }
        for (file in fileKeys) {
            if (directoryKeys.contains(file)) throw BookImportException("Archive path is both a file and directory.")
        }
        for (file in fileKeys) {
            val parts = file.split("/")
            for (end in 1 until parts.size) {
                if (fileKeys.contains(
                        parts.take(end).joinToString("/"),
                    )
                ) {
                    throw BookImportException("Archive file/directory paths collide.")
                }
            }
        }
    }

    /** `__MACOSX` folders and dot-files are ignored rather than rejected. */
    fun isSystemMetadata(path: String): Boolean {
        val parts = path.split("/").filter { it.isNotEmpty() }
        return parts.contains("__MACOSX") || parts.any { it == ".DS_Store" || it.startsWith(".") }
    }

    private val coverExtensions = setOf("jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "tif", "tiff", "bmp")

    /** `BookCoverService.isCoverPath`: `cover.<image extension>` in any directory. */
    fun isCoverPath(path: String): Boolean {
        val component = path.substringAfterLast('/')
        val extension = com.rubleuskia.foreignlanguagelearner.core.text.SwiftText.pathExtension(path)
        val stem = if (extension.isEmpty()) component else component.dropLast(extension.length + 1)
        return stem.lowercase() == "cover" && coverExtensions.contains(extension.lowercase())
    }

    /** The files a strict package may contain besides the manifest-referenced media. */
    fun allowedPaths(manifest: BookManifest): Set<String> =
        setOf(BookManifest.FILE_NAME, manifest.transcript) +
            manifest.tracks.flatMap { listOfNotNull(it.audio, it.subtitle, it.wordTimings) } +
            BookPackageSupplement.entries.map { it.rawValue }

    /** The first file a strict package must not contain, or `null`. */
    fun unreferencedFile(entries: List<BookArchiveEntry>, manifest: BookManifest): String? {
        val allowed = allowedPaths(manifest)
        return entries.firstOrNull {
            it.type == BookArchiveEntry.Type.FILE && !allowed.contains(it.path) && !isCoverPath(it.path) && !isSystemMetadata(it.path)
        }?.path
    }

    /** Rejects a root-level supplement that is not a file or exceeds its own size limit. */
    fun validateSupplements(entries: List<BookArchiveEntry>) {
        val byPath = entries.associateBy { it.path }
        for (supplement in BookPackageSupplement.entries) {
            val entry = byPath[supplement.rawValue] ?: continue
            if (entry.type != BookArchiveEntry.Type.FILE || entry.uncompressedSize > supplement.maximumBytes) {
                throw BookImportException(
                    LocalizableMessage(
                        "Package resource %@ exceeds its %@-byte limit or is not a file.",
                        supplement.rawValue,
                        supplement.maximumBytes.toString(),
                    ),
                )
            }
        }
    }

    /**
     * The staging name of a transcript candidate: SHA-256 of the source path plus `.txt`. The path itself can approach
     * the 255 bytes a file name may have, so a name derived from it must have a fixed length.
     */
    fun candidateName(path: String): String = Sha256.hex(path) + ".txt"
}
