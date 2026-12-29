package com.rubleuskia.foreignlanguagelearner.network.cloud

import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import kotlinx.serialization.Serializable

/** A book of the operator catalog (`GET /v1/catalog/books`); `prepared` marks a ready built-in book shown on the same shelf. */
@Serializable
data class CatalogBook(
    val id: String,
    val title: String,
    val language: String,
    val author: String,
    val genres: List<String>,
    val shelves: List<String>,
    val coverURL: String? = null,
    val duration: String,
    val chapterCount: Int,
    val parentID: String? = null,
    val parentTitle: String? = null,
    val sourceURL: String,
    val sourceVersion: String,
    val excerpt: String? = null,
    val chapters: List<String>? = null,
    val prepared: LibraryBook? = null,
) {
    /** Two listings describe the same book when the id and the source version agree, whatever the other fields say. */
    fun sameAs(other: CatalogBook): Boolean = id == other.id && sourceVersion == other.sourceVersion

    val libraryIdentity: LibraryBook
        get() = prepared ?: LibraryBook(id = id, title = title, language = language, bytes = 0, sha256 = "", author = author)

    companion object {
        const val READY_SHELF = "ready"
        const val READY_SOURCE_URL = "https://wolnelektury.pl/"

        fun ready(book: LibraryBook): CatalogBook = CatalogBook(
            id = book.id,
            title = book.title,
            language = book.language,
            author = book.metadata.author ?: "",
            genres = emptyList(),
            shelves = listOf(READY_SHELF),
            coverURL = book.metadata.coverURL,
            duration = "",
            chapterCount = book.metadata.chapterCount ?: 0,
            parentID = null,
            parentTitle = null,
            sourceURL = book.metadata.credits?.url ?: READY_SOURCE_URL,
            sourceVersion = book.sha256,
            prepared = book,
        )
    }
}

@Serializable
data class CatalogPage(val books: List<CatalogBook>, val cursor: String? = null)
