package com.rubleuskia.foreignlanguagelearner.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.InterfaceLanguage
import com.rubleuskia.foreignlanguagelearner.locale.InterfaceLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(private val deviceSettings: DeviceSettings) : ViewModel() {
    val interfaceLanguage: StateFlow<String> = deviceSettings.interfaceLanguage
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), InterfaceLanguage.DEFAULT)

    /** Stores the choice first, then switches the process locale; activities are recreated by AppCompat. */
    fun selectInterfaceLanguage(tag: String) {
        viewModelScope.launch {
            deviceSettings.setInterfaceLanguage(tag)
            InterfaceLocale.apply(InterfaceLanguage.resolved(tag))
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
