package com.rubleuskia.foreignlanguagelearner.ui.catalog

/** What the catalog tab can do; the stateless content below takes it so tests render without a view model. */
data class CatalogActions(
    val reload: () -> Unit,
    val setSearch: (String) -> Unit,
    val setGenre: (String?) -> Unit,
    val openBook: (String) -> Unit,
    val openGenre: (String) -> Unit,
    val openRequests: () -> Unit,
    val addOwnBook: () -> Unit,
)
