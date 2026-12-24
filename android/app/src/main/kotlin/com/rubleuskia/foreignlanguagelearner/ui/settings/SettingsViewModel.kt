package com.rubleuskia.foreignlanguagelearner.ui.settings

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.data.settings.DeviceSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.InterfaceLanguage
import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.ReaderSettings
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import com.rubleuskia.foreignlanguagelearner.locale.InterfaceLocale
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * `ContextualTranslationSettingsView`: the account, the interface language, the help section (`OnboardingHelpSection`),
 * the cloud-analysis switch, and the Android-only "differentiate without colour" switch of the reader.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val deviceSettings: DeviceSettings,
    private val services: ProfileServices,
    val account: AccountModel,
    private val logExport: DiagnosticLogExport,
) : ViewModel() {
    /** Why the last "Export logs" failed (`ExportLogsButton.errorMessage`); null while there is nothing to show. */
    val exportError: StateFlow<String?> get() = mutableExportError
    private val mutableExportError = MutableStateFlow<String?>(null)

    private val profileSettings: ProfileSettings get() = services.entry.settings()

    val interfaceLanguage: StateFlow<String> = deviceSettings.interfaceLanguage
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), InterfaceLanguage.DEFAULT)

    /** "Show tips" and the tips' state; null until the profile store has answered. */
    val onboarding: StateFlow<OnboardingSettings?> = profileSettings.onboarding
        .map<OnboardingSettings, OnboardingSettings?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    /** True after "Reset tips" was tapped on this screen, for the confirmation line. */
    val tipsReset: StateFlow<Boolean> get() = mutableTipsReset
    private val mutableTipsReset = MutableStateFlow(false)

    val reader: StateFlow<ReaderSettings> = profileSettings.reader
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), ReaderSettings())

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

    fun setTipsEnabled(enabled: Boolean) {
        viewModelScope.launch { profileSettings.setOnboardingEnabled(enabled) }
    }

    /** "Reset tips": every tip and tour stage shows again (`OnboardingPreferences.reset`). */
    fun resetTips() {
        viewModelScope.launch {
            profileSettings.resetOnboarding()
            mutableTipsReset.value = true
        }
    }

    /**
     * "Differentiate without colour": iOS reads the system accessibility setting; Android has no such setting for
     * apps, so the reader's own switch stands in (see DECISIONS.md).
     */
    fun setDifferentiateWithoutColor(enabled: Boolean) {
        viewModelScope.launch { profileSettings.setReaderDifferentiateWithoutColor(enabled) }
    }

    /** The save sheet returned a document: the diagnostic log is written into it. */
    fun exportLogs(resolver: ContentResolver, target: Uri) {
        viewModelScope.launch {
            try {
                logExport.write(resolver, target)
            } catch (error: CancellationException) {
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                mutableExportError.value = error.message ?: error.toString()
            }
        }
    }

    fun clearExportError() {
        mutableExportError.value = null
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
