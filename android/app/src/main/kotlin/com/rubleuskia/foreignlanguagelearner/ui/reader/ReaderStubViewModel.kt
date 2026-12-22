package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.ui.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class ReaderStubViewModel @Inject constructor(handle: SavedStateHandle, services: ProfileServices) : ViewModel() {
    private val route = handle.toRoute<Route.Reader>()
    val title = services.entry.libraryRepository().observeItem(UUID.fromString(route.itemID))
        .map { it?.title.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), "")
}
