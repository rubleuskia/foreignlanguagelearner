package com.rubleuskia.foreignlanguagelearner.data.library

import com.rubleuskia.foreignlanguagelearner.data.model.UuidSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** `ImportJournals/<transactionID>.json`: written before the staged book moves into the library. */
@Serializable
data class ImportJournal(
    @Serializable(with = UuidSerializer::class) val transactionID: UUID,
    @Serializable(with = UuidSerializer::class) val itemID: UUID,
    val state: State,
) {
    @Serializable
    enum class State {
        @SerialName("prepared")
        PREPARED,

        @SerialName("committed")
        COMMITTED,
    }
}

/** `DeleteJournals/<transactionID>.json`: the book folder sits in `LibraryTrash/<transactionID>` meanwhile. */
@Serializable
data class LibraryDeleteTransaction(
    @Serializable(with = UuidSerializer::class) val transactionID: UUID,
    @Serializable(with = UuidSerializer::class) val itemID: UUID,
)

/**
 * `ResourceJournals/<id>.json`: a resource update staged a new generation under
 * `Library/<itemID>/resource-updates/<id>/` and lists the files it makes obsolete.
 */
@Serializable
data class BookResourceJournal(
    @Serializable(with = UuidSerializer::class) val id: UUID,
    @Serializable(with = UuidSerializer::class) val itemID: UUID,
    val obsoleteFiles: List<String> = emptyList(),
    @Serializable(with = UuidSerializer::class) val stagingID: UUID? = null,
) {
    val prefix: String get() = "$GENERATIONS_DIRECTORY/${id.toString().uppercase()}"

    fun directory(paths: LibraryPaths): File = File(paths.bookDirectory(itemID), prefix)

    companion object {
        const val GENERATIONS_DIRECTORY = "resource-updates"
    }
}

/** Journals are small pretty-printed JSON files written atomically (temporary file + rename). */
object JournalFiles {
    val json: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    inline fun <reified T> write(file: File, value: T) {
        writeAtomically(file, json.encodeToString(value).toByteArray())
    }

    /** Null when the file is missing or is not a journal of this type. */
    inline fun <reified T> read(file: File): T? =
        runCatching { json.decodeFromString<T>(file.readText()) }.getOrNull()

    @Throws(IOException::class)
    fun writeAtomically(file: File, bytes: ByteArray) {
        val parent = file.parentFile ?: throw IOException("No parent for $file")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create $parent")
        val temporary = File(parent, ".${file.name}.tmp")
        temporary.writeBytes(bytes)
        Files.move(
            temporary.toPath(),
            file.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    }

    /** The UUID a `<id>.json` journal file is named after, or null for any other file. */
    fun journalID(file: File): UUID? {
        if (file.extension != "json") return null
        return runCatching { UUID.fromString(file.nameWithoutExtension) }.getOrNull()
    }

    fun journals(root: File): List<File> =
        root.listFiles()?.filter { !it.name.startsWith(".") && it.extension == "json" }?.sortedBy { it.name }.orEmpty()
}
