package com.rubleuskia.foreignlanguagelearner.network.cloud

import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import kotlinx.serialization.Serializable

/**
 * A book of the operator catalog (`GET /v1/catalog/books`); `prepared` marks a built-in book shown in the same lists,
 * which is free for everyone.
 */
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

        /**
         * The built-in [book]; its [twin] in the open catalog gives what the built-in library does not know of it. The
         * cover is the one the library names (`coverURL` of its metadata), else the twin's.
         */
        fun ready(book: LibraryBook, twin: CatalogBook? = null): CatalogBook = CatalogBook(
            id = book.id,
            title = book.title,
            language = book.language,
            author = book.metadata.author ?: "",
            genres = twin?.genres.orEmpty(),
            shelves = listOf(READY_SHELF) + twin?.shelves.orEmpty(),
            coverURL = book.metadata.coverURL ?: twin?.coverURL,
            duration = twin?.duration.orEmpty(),
            chapterCount = book.metadata.chapterCount ?: 0,
            parentID = null,
            parentTitle = null,
            sourceURL = book.metadata.credits?.url ?: READY_SOURCE_URL,
            sourceVersion = book.sha256,
            prepared = book,
        )

        /**
         * The built-in books [ready] and the open [catalog] as one list: a built-in book takes the place of its twin,
         * the book of the catalog with the same address at the provider.
         */
        fun merged(ready: List<LibraryBook>, catalog: List<CatalogBook>): List<CatalogBook> {
            val sources = ready.mapNotNullTo(HashSet()) { it.metadata.credits?.url }
            val twins = catalog.filter { it.sourceURL in sources }.asReversed().associateBy { it.sourceURL }
            return ready.map { ready(it, twins[it.metadata.credits?.url]) } + catalog.filter { it.sourceURL !in sources }
        }
    }
}

@Serializable
data class CatalogPage(val books: List<CatalogBook>, val cursor: String? = null)
