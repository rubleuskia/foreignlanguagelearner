package com.rubleuskia.foreignlanguagelearner.ui.book

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class BookFilesViewModel @Inject constructor(handle: SavedStateHandle, services: ProfileServices) : ViewModel() {
    private val route = handle.toRoute<Route.BookFiles>()
    val item = services.entry.libraryRepository().observeItem(UUID.fromString(route.itemID))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)
}
