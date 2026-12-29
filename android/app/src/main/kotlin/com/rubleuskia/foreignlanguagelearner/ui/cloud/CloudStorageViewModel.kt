package com.rubleuskia.foreignlanguagelearner.ui.cloud

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.cloud.CloudStorage
import com.rubleuskia.foreignlanguagelearner.cloud.CloudStorageState
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** "Books in the cloud" over the [CloudStorage] of the open profile. */
@HiltViewModel
class CloudStorageViewModel @Inject constructor(services: CatalogServices) : ViewModel() {
    private val storage = CloudStorage(services.entry.cloudAlignment())
    val state: StateFlow<CloudStorageState> = storage.state

    fun load() {
        viewModelScope.launch { storage.load() }
    }

    fun delete(id: String) {
        viewModelScope.launch { storage.delete(id) }
    }
}
