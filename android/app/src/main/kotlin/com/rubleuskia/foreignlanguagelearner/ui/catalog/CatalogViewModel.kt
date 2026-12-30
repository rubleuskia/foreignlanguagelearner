package com.rubleuskia.foreignlanguagelearner.ui.catalog

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogModel
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogState
import com.rubleuskia.foreignlanguagelearner.core.text.SearchQuery
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.library.BuiltinLibraryIdentity
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The shelves of `CatalogView.shelves`, in display order. */
enum class CatalogShelf(val id: String, @StringRes val title: Int) {
    READY("ready", R.string.free_books),
    NOVELS("novels", R.string.novels),
    CRIME("crime", R.string.crime),
    ADVENTURE("adventure", R.string.adventure),
    FAIRY_TALES("fairy-tales", R.string.fairy_tales),
    SHORT_STORIES("short-stories", R.string.short_stories),
    POETRY("poetry", R.string.poetry),
    DRAMA("drama", R.string.drama),
    ESSAYS("essays", R.string.essays),
    OTHER("other", R.string.other_works),
    ;

    companion object {
        fun byId(id: String): CatalogShelf? = entries.firstOrNull { it.id == id }
    }
}

/** The catalog tab and its pages: the model's state, the library (for "Open book") and the search and genre filter. */
data class CatalogUiState(
    val catalog: CatalogState = CatalogState(),
    val items: List<LearningItemEntity> = emptyList(),
    val search: String = "",
    val genre: String? = null,
) {
    /** Loading shows one sign: a line in the empty list, or the pull indicator over the books already there. */
    val firstLoad: Boolean get() = catalog.loading && catalog.books.isEmpty()

    /** An empty list after a failure says nothing about the search: the failure above explains it. */
    val foundNothing: Boolean
        get() = !catalog.loading && catalog.error == null && filtered.isEmpty() &&
            (catalog.legacyError == null || catalog.books.isNotEmpty())

    val query: SearchQuery get() = SearchQuery(search)

    /** Books matching the search and the genre; parts of an offered collection show only while searching. */
    val filtered: List<CatalogBook>
        get() {
            val query = query
            return (if (query.isEmpty) catalog.shelfBooks else catalog.books).filter { book ->
                query.matches("${book.title} ${book.author}") && (genre == null || genre in book.shelves)
            }
        }

    /** A guest's free books stand above the catalog in a grid of their own; a genre without free books has none. */
    val showsFreeShelf: Boolean
        get() = !catalog.hasCatalogAccess && query.isEmpty && (genre == null || filtered.any { it.prepared != null })

    val shelves: List<CatalogShelf>
        get() = CatalogShelf.entries.filter { catalog.hasCatalogAccess || it != CatalogShelf.READY }

    fun shelf(shelf: CatalogShelf): List<CatalogBook> = filtered.filter { shelf.id in it.shelves }

    fun existing(book: CatalogBook): LearningItemEntity? = BuiltinLibraryIdentity.existing(book.id, items)

    fun book(id: String): CatalogBook? = catalog.book(id)
}

/** The catalog screens over the profile's [CatalogModel]; one instance per screen, the model is shared. */
@HiltViewModel
class CatalogViewModel @Inject constructor(private val services: CatalogServices) : ViewModel() {
    private val model: CatalogModel get() = services.entry.catalog()
    private val filter = MutableStateFlow(CatalogUiState())

    val state: StateFlow<CatalogUiState> = combine(
        model.state,
        services.entry.libraryRepository().observeItems(),
        filter,
    ) { catalog, items, local ->
        local.copy(catalog = catalog, items = items)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        CatalogUiState(catalog = model.state.value),
    )

    init {
        reload(force = false)
    }

    fun reload(force: Boolean = true) {
        viewModelScope.launch { model.reload(force) }
    }

    fun setSearch(text: String) = filter.update { it.copy(search = text) }

    fun setGenre(id: String?) = filter.update { it.copy(genre = id) }

    fun start(book: CatalogBook) {
        model.start(book)
    }

    fun download(book: CatalogBook) {
        model.download(book)
    }

    /** The excerpt and chapters of a book page; the result lands in `catalog.details`. */
    fun loadDetail(book: CatalogBook) {
        viewModelScope.launch { model.detail(book) }
    }

    fun clearError() = model.clearError()

    fun dismissLimit() = model.dismissLimit()

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
