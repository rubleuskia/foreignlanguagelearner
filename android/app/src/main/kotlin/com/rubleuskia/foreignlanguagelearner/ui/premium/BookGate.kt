package com.rubleuskia.foreignlanguagelearner.ui.premium

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.CatalogBookGate
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** What stands at a reader's route before the book. */
data class BookGateState(
    /** The book may be read: the reader is shown from here on, whatever happens to Premium later. */
    val open: Boolean = false,
    /** The device keeps the book closed and the backend is being asked. */
    val checking: Boolean = false,
    /** Why the book stays closed. */
    val limit: LibraryLimit? = null,
    /** The catalog id of the closed book, for "Keep this book for free". */
    val catalogBook: String? = null,
)

/**
 * Decides at a reader's route whether its book opens. Every way into a book ends at one of the two reader routes, so
 * this is where a catalog book that was added with Premium stays closed once Premium has ended. While the limits page
 * is up, a purchase, a free place or an answer from the backend opens the book by itself.
 */
@HiltViewModel
class BookGateViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val services: ProfileServices,
    private val gate: CatalogBookGate,
) : ViewModel() {
    private val _state = MutableStateFlow(BookGateState())
    val state: StateFlow<BookGateState> = _state.asStateFlow()

    init {
        val itemID = UUID.fromString(checkNotNull(handle.get<String>(Route.READER_ITEM_ID)))
        viewModelScope.launch {
            // An own book, a video and a book that is gone have no catalog id: the reader deals with them.
            val catalogBook = services.entry.libraryRepository().item(itemID)?.builtinLibraryID
            if (catalogBook != null && gate.stored(catalogBook) != CatalogBookAccess.State.OPEN) {
                _state.value = BookGateState(checking = true)
                if (gate.checked(catalogBook) != CatalogBookAccess.State.OPEN) waitUntilOpen(catalogBook)
            }
            _state.value = BookGateState(open = true)
        }
    }

    private suspend fun waitUntilOpen(catalogBook: String) {
        gate.states(catalogBook).takeWhile { it != CatalogBookAccess.State.OPEN }.collect {
            _state.value = BookGateState(limit = LibraryLimit.closing(it), catalogBook = catalogBook)
        }
    }
}

/**
 * [book] once it may be read; for a closed one the limits page ([sheet]), which [onClose] leaves together with the
 * route. The reader, its view models and its audio do not exist before the book is open.
 */
@Composable
fun BookGate(
    onClose: () -> Unit,
    viewModel: BookGateViewModel = hiltViewModel(),
    sheet: @Composable (LibraryLimit, catalogBook: String?) -> Unit = { limit, catalogBook ->
        LibraryLimitSheet(onClose) { PremiumScreen(limit, catalogBook) }
    },
    book: @Composable () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val limit = state.limit
    when {
        state.open -> book()
        limit != null || state.checking -> {
            ClosedBook(checking = state.checking)
            if (limit != null) sheet(limit, state.catalogBook)
        }
    }
}

/** Under the limits page, and while the backend is asked whether Premium was renewed. */
@Composable
private fun ClosedBook(checking: Boolean) {
    Column(
        Modifier.fillMaxSize().testTag("book.closed"),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.needs_premium), style = MaterialTheme.typography.titleMedium)
        if (checking) CircularProgressIndicator()
    }
}
