@file:Suppress("MatchingDeclarationName")

package com.rubleuskia.foreignlanguagelearner.data.importing

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.library.LibraryPaths
import com.rubleuskia.foreignlanguagelearner.data.profile.ProfileStorage
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import java.io.File
import java.io.FileOutputStream

/** One second per kilobyte of "audio"; a file that starts with `video` also carries video. */
class FakeMediaProbe : MediaProbe {
    override suspend fun probe(file: File, name: String): MediaInfo {
        val bytes = file.readBytes()
        if (bytes.isEmpty() || bytes.decodeToString().startsWith("not-media")) {
            throw com.rubleuskia.foreignlanguagelearner.core.book.BookImportException(
                "Audio cannot be played: $name",
            )
        }
        return MediaInfo(
            duration = bytes.size / 1024.0 + 1.0,
            hasAudio = true,
            hasVideo = bytes.decodeToString().startsWith("video"),
        )
    }
}

fun guestPaths(root: File): LibraryPaths =
    LibraryPaths(
        ProfileStorage(ProfileStorage.Roots(File(root, "files"), File(root, "caches"))),
        AccountProfile.GUEST_ID,
    )

/** Writes a ZIP with the given entries; a name ending in `/` is a directory. */
fun zip(file: File, entries: Map<String, ByteArray>, symlinks: Map<String, String> = emptyMap()): File {
    ZipArchiveOutputStream(FileOutputStream(file)).use { output ->
        for ((name, bytes) in entries) {
            output.putArchiveEntry(ZipArchiveEntry(name))
            if (!name.endsWith("/")) output.write(bytes)
            output.closeArchiveEntry()
        }
        for ((name, target) in symlinks) {
            val entry = ZipArchiveEntry(name)
            entry.unixMode = UnixStat.LINK_FLAG or UnixStat.DEFAULT_LINK_PERM
            output.putArchiveEntry(entry)
            output.write(target.toByteArray())
            output.closeArchiveEntry()
        }
    }
    return file
}

private typealias UnixStat = org.apache.commons.compress.archivers.zip.UnixStat
