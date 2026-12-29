package com.rubleuskia.foreignlanguagelearner.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A book of the built-in library as the catalog lists it; the optional fields fall back to the bundled metadata. */
@Serializable
data class LibraryBook(
    val id: String,
    val title: String,
    val language: String,
    val bytes: Long,
    val sha256: String,
    val author: String? = null,
    val authorInfo: Map<String, String>? = null,
    val authorURL: String? = null,
    val coverName: String? = null,
    val coverURL: String? = null,
    val chapterCount: Int? = null,
    val contentFingerprint: String? = null,
) {
    val metadata: LibraryBookMetadata
        get() {
            val fallback = LibraryBookMetadata.bundled[id] ?: LibraryBookMetadata()
            return LibraryBookMetadata(
                author = author ?: fallback.author,
                authorInfo = authorInfo ?: fallback.authorInfo,
                authorURL = authorURL ?: fallback.authorURL,
                coverName = coverName ?: fallback.coverName,
                coverURL = coverURL ?: fallback.coverURL,
                chapterCount = chapterCount ?: fallback.chapterCount,
                contentFingerprint = contentFingerprint ?: fallback.contentFingerprint,
                credits = fallback.credits,
            )
        }
}

/** Author and cover details; `BookLibraryMetadata.json` of the iOS app is the fallback for books the catalog lists bare. */
@Serializable
data class LibraryBookMetadata(
    val author: String? = null,
    val authorInfo: Map<String, String>? = null,
    val authorURL: String? = null,
    val coverName: String? = null,
    val coverURL: String? = null,
    val chapterCount: Int? = null,
    val contentFingerprint: String? = null,
    /** Only from the bundled file: the library API does not carry it. */
    val credits: BookCredits? = null,
) {
    fun biography(language: String): String? = authorInfo?.get(language) ?: authorInfo?.get("en")

    /** Only an https link with a host is offered as "About the author". */
    val sourceURL: String?
        get() = authorURL?.takeIf { isHttps(it) }

    private fun isHttps(value: String): Boolean {
        val url = value.toHttpUrlOrNull() ?: return false
        return url.scheme == "https" && url.host.isNotEmpty()
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        val bundled: Map<String, LibraryBookMetadata> by lazy {
            val stream = LibraryBookMetadata::class.java.getResourceAsStream("/BookLibraryMetadata.json")
            stream?.use {
                runCatching {
                    json.decodeFromString<Map<String, LibraryBookMetadata>>(
                        it.readBytes().decodeToString(),
                    )
                }.getOrNull()
            }
                .orEmpty()
        }
    }
}

/** Where a prepared book comes from and under which licences, as its source files state (`BookCredits` on iOS). */
@Serializable
data class BookCredits(
    val url: String,
    val translator: String? = null,
    val narrator: String,
    val director: String,
    /** `null` when the text is in the public domain. */
    val textLicense: License? = null,
    val recordingLicenses: List<License>,
) {
    @Serializable
    data class License(val name: String, val url: String)
}
