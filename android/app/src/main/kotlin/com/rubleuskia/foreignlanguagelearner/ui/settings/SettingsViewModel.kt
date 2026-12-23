package com.rubleuskia.foreignlanguagelearner.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.InterfaceLanguage
import com.rubleuskia.foreignlanguagelearner.locale.InterfaceLocale
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** `ContextualTranslationSettingsView`: the account, the interface language and the cloud-analysis switch. */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val deviceSettings: DeviceSettings,
    val account: AccountModel,
) : ViewModel() {
    val interfaceLanguage: StateFlow<String> = deviceSettings.interfaceLanguage
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), InterfaceLanguage.DEFAULT)

    /** "Enable cloud analysis" (`contextAnalysis.cloudEnabled`), a device setting as on iOS. */
    val cloudAnalysisEnabled: StateFlow<Boolean> = deviceSettings.isCloudAnalysisEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), false)

    /** Stores the choice first, then switches the process locale; activities are recreated by AppCompat. */
    fun selectInterfaceLanguage(tag: String) {
        viewModelScope.launch {
            deviceSettings.setInterfaceLanguage(tag)
            InterfaceLocale.apply(InterfaceLanguage.resolved(tag))
        }
    }

    fun setCloudAnalysisEnabled(enabled: Boolean) {
        viewModelScope.launch { deviceSettings.setCloudAnalysisEnabled(enabled) }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
