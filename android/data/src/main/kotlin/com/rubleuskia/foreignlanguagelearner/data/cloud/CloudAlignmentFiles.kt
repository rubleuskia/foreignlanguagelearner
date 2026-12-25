package com.rubleuskia.foreignlanguagelearner.data.cloud

import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestException
import com.rubleuskia.foreignlanguagelearner.core.book.BookManifestValidator
import com.rubleuskia.foreignlanguagelearner.core.json.SwiftJson
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.Sha256
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.importing.ImportSource
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import kotlin.coroutines.coroutineContext

/** A refused file of the cloud alignment wizard; the message is the English key the UI localizes. */
class CloudAlignmentFilesException(message: String) :
    IOException(message),
    LocalizableFailure {
    override val text = LocalizableMessage(message)
}

/**
 * The files of the cloud alignment wizard (`CloudAlignmentFiles.swift`): the selected audio and text are staged under
 * [stage], then [buildPackage] builds `input.zip` — `audio-%04d.<ext>` tracks in natural filename order, `text.txt|epub`
 * and `input.json` — whose size and SHA-256 the alignment request carries.
 */
object CloudAlignmentFiles {
    /**
     * The largest prepared ZIP the backend takes (`BookRepository.ArchiveLimit`). A technical bound: what a learner may
     * synchronize is bounded by the Premium hours, not by the size of the files.
     */
    const val MAXIMUM_BYTES = 2_000_000_000L
    const val MAXIMUM_TEXT_BYTES = 10_000_000L
    const val PACKAGE_NAME = "input.zip"
    const val MANIFEST_NAME = "input.json"
    val audioExtensions: Set<String> = setOf("mp3", "m4a", "wav")
    private val textExtensions: Set<String> = setOf("txt", "epub")
    private const val MAXIMUM_ZIP_ENTRIES = 1000

    /** Audio does not compress: tracks that expand beyond the package bound cannot fit the package either. */
    private const val MAXIMUM_ZIP_EXPANDED_BYTES = MAXIMUM_BYTES
    private const val MAXIMUM_TRACKS = 500
    private const val MAXIMUM_EPUB_ENTRIES = 5000
    private const val MAXIMUM_EPUB_EXPANDED_BYTES = 200_000_000L
    private const val MAXIMUM_MIMETYPE_BYTES = 100L
    private const val EPUB_MIMETYPE = "application/epub+zip"
    private const val COPY_BUFFER = 1024 * 1024
    private const val SCHEMA_VERSION = 1

    /** What the alignment request describes: the size and digest of the prepared ZIP. */
    data class Package(val bytes: Long, val sha256: String)

    /** `input.json`: the manifest the aligner reads, with the tracks in playing order. */
    @Serializable
    data class Manifest(val schemaVersion: Int, val audio: List<String>, val text: String)

    /**
     * Copies a selected file into [directory] under a fresh name after checking its extension, its size and, for a
     * ZIP, TXT or EPUB, its contents. Returns the staged file name. Audio may take [maximumBytes], which tests lower.
     */
    @Throws(CloudAlignmentFilesException::class, IOException::class)
    suspend fun stage(
        source: ImportSource,
        audio: Boolean,
        directory: File,
        maximumBytes: Long = MAXIMUM_BYTES,
    ): String {
        val extension = source.extension
        val rules = if (audio) AUDIO_RULES else TEXT_RULES
        val limit = if (audio) maximumBytes else MAXIMUM_TEXT_BYTES
        if (extension !in rules.extensions) throw CloudAlignmentFilesException(rules.formatMessage)
        val known = source.size
        if (known != null && (known <= 0 || known > limit)) throw CloudAlignmentFilesException(rules.sizeMessage)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create $directory")
        val name = "${UUID.randomUUID().toString().uppercase(Locale.ROOT)}.$extension"
        val target = File(directory, name)
        try {
            val copied = source.open().use { input -> copy(input, target, limit) }
            if (copied <= 0) throw CloudAlignmentFilesException(rules.sizeMessage)
            validateStaged(extension, target)
            return name
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            target.delete()
            throw error
        }
    }

    /** What a selected audio or text file must satisfy before it is staged. */
    private class SelectionRules(
        val extensions: Set<String>,
        val formatMessage: String,
        val sizeMessage: String,
    )

    private val AUDIO_RULES = SelectionRules(
        extensions = audioExtensions + "zip",
        formatMessage = Messages.AUDIO_FORMAT,
        sizeMessage = Messages.AUDIO_SIZE,
    )

    private val TEXT_RULES = SelectionRules(
        extensions = textExtensions,
        formatMessage = Messages.TEXT_FORMAT,
        sizeMessage = Messages.TEXT_SIZE,
    )

    private fun validateStaged(extension: String, target: File) {
        when (extension) {
            "zip" -> audioEntries(target)
            "txt" -> validateText(target)
            "epub" -> validateEpub(target)
        }
    }

    /** Streams [input] into [target], refusing more than [limit] bytes; returns the byte count. */
    @Throws(CloudAlignmentFilesException::class, IOException::class)
    suspend fun copy(input: InputStream, target: File, limit: Long): Long {
        val buffer = ByteArray(COPY_BUFFER)
        var count = 0L
        target.outputStream().use { output ->
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                count += read
                if (count > limit) throw CloudAlignmentFilesException(Messages.FILE_TOO_LARGE)
                output.write(buffer, 0, read)
            }
        }
        return count
    }

    private fun validateText(file: File) {
        val text = BookManifestValidator.decodeUtf8(file.readBytes())
        if (text == null || text.isBlank()) throw CloudAlignmentFilesException(Messages.EMPTY_TEXT)
    }

    private fun validateEpub(file: File) {
        ZipFile.builder().setFile(file).get().use { archive ->
            val entries = archive.entries.toList()
            val expanded = entries.sumOf { it.size.coerceAtLeast(0) }
            val mimetype = archive.getEntry("mimetype")
            if (entries.size > MAXIMUM_EPUB_ENTRIES || expanded > MAXIMUM_EPUB_EXPANDED_BYTES ||
                mimetype == null || mimetype.size >= MAXIMUM_MIMETYPE_BYTES
            ) {
                throw CloudAlignmentFilesException(Messages.INVALID_EPUB)
            }
            val declared = archive.getInputStream(mimetype).use { it.readBytes() }.decodeToString().trim()
            if (declared != EPUB_MIMETYPE) throw CloudAlignmentFilesException(Messages.INVALID_EPUB)
        }
    }

    /** The audio tracks of a selected ZIP in Finder order, after the same path checks as a book package. */
    @Throws(CloudAlignmentFilesException::class, IOException::class)
    fun audioEntries(file: File): List<ZipArchiveEntry> = ZipFile.builder().setFile(file).get().use { audioEntries(it) }

    private fun audioEntries(archive: ZipFile): List<ZipArchiveEntry> {
        val entries = archive.entries.toList()
        if (entries.size > MAXIMUM_ZIP_ENTRIES || entries.sumOf { it.size.coerceAtLeast(0) } > MAXIMUM_ZIP_EXPANDED_BYTES) {
            throw CloudAlignmentFilesException(Messages.ZIP_TOO_LARGE)
        }
        val seen = HashSet<String>()
        val tracks = ArrayList<ZipArchiveEntry>()
        for (entry in entries) {
            val path = entry.name.removeSuffix("/")
            validateEntryPath(entry, path, seen)
            if (entry.isDirectory) continue
            val components = path.split('/')
            if (components.any { it.startsWith(".") || it == "__MACOSX" }) continue
            if (path.substringAfterLast('.', "").lowercase(Locale.ROOT) !in audioExtensions) {
                throw CloudAlignmentFilesException(Messages.ZIP_WRONG_TRACKS)
            }
            tracks += entry
        }
        if (tracks.isEmpty() || tracks.size > MAXIMUM_TRACKS) {
            throw CloudAlignmentFilesException(Messages.ZIP_TRACK_COUNT)
        }
        return tracks.sortedWith(BookImportService.naturalPathOrder)
    }

    private fun validateEntryPath(entry: ZipArchiveEntry, path: String, seen: MutableSet<String>) {
        try {
            BookManifestValidator.validatePath(path)
        } catch (error: BookManifestException) {
            throw CloudAlignmentFilesException(Messages.ZIP_UNSAFE_PATHS).apply { initCause(error) }
        }
        if (entry.isUnixSymlink || !seen.add(BookManifestValidator.normalizedCollisionKey(path))) {
            throw CloudAlignmentFilesException(Messages.ZIP_UNSAFE_PATHS)
        }
    }

    /**
     * Builds `input.zip` in [directory] from the staged [audio] (a track or a ZIP of tracks) and [text]; the result
     * replaces an earlier package. Every file is streamed from where it is straight into the ZIP: a package of gigabytes
     * needs neither memory nor a second copy on disk of that size. The ZIP may not exceed [maximumBytes], which tests lower.
     */
    @Throws(CloudAlignmentFilesException::class, IOException::class)
    suspend fun buildPackage(
        audio: String,
        text: String,
        directory: File,
        maximumBytes: Long = MAXIMUM_BYTES,
    ): Package {
        val temporary = File(directory, "building-${UUID.randomUUID()}")
        if (!temporary.mkdirs()) throw IOException("Cannot create $temporary")
        try {
            val output = File(temporary, PACKAGE_NAME)
            val source = File(directory, audio)
            val extension = source.extension.lowercase(Locale.ROOT)
            if (extension == "zip") {
                ZipFile.builder().setFile(source).get().use { archive ->
                    write(output, tracks(archive), File(directory, text), maximumBytes)
                }
            } else {
                write(
                    output,
                    listOf(Part("audio.$extension") { source.inputStream() }),
                    File(directory, text),
                    maximumBytes,
                )
            }
            val result = inspect(output)
            if (result.bytes > maximumBytes) throw CloudAlignmentFilesException(Messages.PACKAGE_TOO_LARGE)
            val final = File(directory, PACKAGE_NAME)
            if (final.exists() && !final.delete()) throw IOException("Cannot replace $final")
            if (!output.renameTo(final)) {
                output.copyTo(final, overwrite = true)
            }
            return result
        } finally {
            temporary.deleteRecursively()
        }
    }

    /** One file of the package: its name there, where its bytes come from and, for a ZIP entry, the checksum they must have. */
    private class Part(val name: String, val crc: Long? = null, val open: () -> InputStream)

    /** `audio-%04d.<ext>` for every track of a selected ZIP, in playing order. */
    private fun tracks(archive: ZipFile): List<Part> = audioEntries(archive).mapIndexed { index, entry ->
        val extension = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        Part(String.format(Locale.ROOT, "audio-%04d.%s", index, extension), entry.crc) { archive.getInputStream(entry) }
    }

    /** Writes the tracks, the text and `input.json` into [output], stopping as soon as it passes [maximumBytes]. */
    private suspend fun write(output: File, tracks: List<Part>, text: File, maximumBytes: Long) {
        val textName = "text.${text.extension.lowercase(Locale.ROOT)}"
        val manifest = SwiftJson.encode(
            Manifest.serializer(),
            Manifest(SCHEMA_VERSION, tracks.map { it.name }, textName),
            SwiftJson.Format.compact,
        ).toByteArray()
        val parts = tracks + Part(textName) { text.inputStream() } + Part(MANIFEST_NAME) { manifest.inputStream() }
        val buffer = ByteArray(COPY_BUFFER)
        ZipArchiveOutputStream(output).use { zip ->
            zip.setMethod(ZipEntry.DEFLATED)
            for (part in parts) {
                zip.putArchiveEntry(ZipArchiveEntry(part.name))
                val crc = part.open().use { input -> compress(input, zip, buffer, maximumBytes) }
                zip.closeArchiveEntry()
                if (part.crc != null && part.crc != crc) throw CloudAlignmentFilesException(Messages.ZIP_DAMAGED)
            }
        }
    }

    /** Streams [input] into the open entry of [zip] and returns the CRC-32 of what was read. */
    private suspend fun compress(
        input: InputStream,
        zip: ZipArchiveOutputStream,
        buffer: ByteArray,
        maximumBytes: Long,
    ): Long {
        val crc = CRC32()
        while (true) {
            coroutineContext.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            crc.update(buffer, 0, read)
            zip.write(buffer, 0, read)
            if (zip.bytesWritten > maximumBytes) throw CloudAlignmentFilesException(Messages.PACKAGE_TOO_LARGE)
        }
        return crc.value
    }

    /**
     * The lower-case SHA-256 of every audio file of the staged [audio], in playing order: of the track as it was chosen,
     * or of each track of a chosen ZIP. The backend recognizes the provider's recording of a catalog book by them.
     */
    @Throws(CloudAlignmentFilesException::class, IOException::class)
    suspend fun audioHashes(audio: File): List<String> {
        if (audio.extension.lowercase(Locale.ROOT) != "zip") return listOf(audio.inputStream().use { sha256(it) })
        return ZipFile.builder().setFile(audio).get().use { archive ->
            audioEntries(archive).map { entry -> archive.getInputStream(entry).use { sha256(it) } }
        }
    }

    /** The lower-case SHA-256 of [input], read in chunks: a track of gigabytes needs no memory. The caller closes it. */
    @Throws(IOException::class)
    suspend fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(COPY_BUFFER)
        while (true) {
            coroutineContext.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** The size and lower-case SHA-256 of a file. */
    @Throws(IOException::class)
    fun inspect(file: File): Package = Package(file.length(), file.inputStream().use { Sha256.hex(it) })

    /** Every message a check can fail with: English iOS keys, which the UI localizes (`Localize.text`). */
    object Messages {
        const val AUDIO_FORMAT = "Choose MP3, M4A, WAV or an audio ZIP."
        const val AUDIO_SIZE = "Audio or ZIP must be between 1 byte and 2 GB."
        const val TEXT_FORMAT = "Choose UTF-8 TXT or EPUB."
        const val TEXT_SIZE = "Book text must be between 1 byte and 10 MB."
        const val FILE_TOO_LARGE = "File exceeds the size limit."
        const val EMPTY_TEXT = "Choose a nonempty UTF-8 TXT file."
        const val INVALID_EPUB = "Invalid EPUB file."
        const val ZIP_TOO_LARGE = "Audio ZIP contains too many files or expands beyond 2 GB."
        const val ZIP_UNSAFE_PATHS = "Audio ZIP contains unsafe or duplicate paths."
        const val ZIP_WRONG_TRACKS = "Audio ZIP must contain only MP3, M4A or WAV tracks."
        const val ZIP_TRACK_COUNT = "Choose a ZIP with 1–500 audio tracks."
        const val ZIP_DAMAGED = "Audio ZIP is damaged."
        const val PACKAGE_TOO_LARGE = "The prepared ZIP exceeds 2 GB. Choose smaller files."

        val all: List<String> = listOf(
            AUDIO_FORMAT, AUDIO_SIZE, TEXT_FORMAT, TEXT_SIZE, FILE_TOO_LARGE, EMPTY_TEXT, INVALID_EPUB,
            ZIP_TOO_LARGE, ZIP_UNSAFE_PATHS, ZIP_WRONG_TRACKS, ZIP_TRACK_COUNT, ZIP_DAMAGED, PACKAGE_TOO_LARGE,
        )
    }
}
