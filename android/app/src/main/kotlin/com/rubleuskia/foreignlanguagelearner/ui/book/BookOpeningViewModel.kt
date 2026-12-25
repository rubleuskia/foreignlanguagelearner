package com.rubleuskia.foreignlanguagelearner.ui.book

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/**
 * Moves a book to "Continue reading" when its reader opens; every way into a book ends at one of the two reader
 * routes. Play alone is not enough: a book without audio, or one read in silence, never reaches it.
 * It lives as long as the reader's page, so a rotation is not another opening. A catalog book that stays closed
 * because Premium has ended (`BookGate`) is not opened and does not come here.
 */
@HiltViewModel
class BookOpeningViewModel @Inject constructor(handle: SavedStateHandle, services: ProfileServices) : ViewModel() {
    init {
        val itemID = UUID.fromString(checkNotNull(handle.get<String>(Route.READER_ITEM_ID)))
        viewModelScope.launch { services.entry.libraryRepository().markPlayed(itemID) }
    }
}
