package com.rubleuskia.foreignlanguagelearner.ui.update

import androidx.lifecycle.ViewModel
import com.rubleuskia.foreignlanguagelearner.network.http.AppUpdateGate
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class AppUpdateViewModel @Inject constructor(gate: AppUpdateGate) : ViewModel() {
    val required = gate.required
}
