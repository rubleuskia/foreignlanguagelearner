package com.rubleuskia.foreignlanguagelearner.ui.premium

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate.Purpose
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The import page the learner wanted, and why the Premium page stands in front of it. */
data class StoppedEntry(val route: Any, val limit: LibraryLimit)

@HiltViewModel
class OwnBookEntryViewModel @Inject constructor(
    private val services: CatalogServices,
    private val gate: PersonalBookGate,
) : ViewModel() {
    private val _stopped = MutableStateFlow<StoppedEntry?>(null)
    val stopped: StateFlow<StoppedEntry?> = _stopped.asStateFlow()

    /** Runs [proceed] unless the device knows that own files need Premium first. */
    fun open(route: Any, proceed: () -> Unit) {
        viewModelScope.launch {
            val limit = when {
                route != Route.CloudAlignment -> gate.knownObstacle(Purpose.BOOK)
                // A book already sent is followed and imported there without Premium.
                services.entry.cloudAlignment().state.value.hasRequests -> null
                else -> gate.knownObstacle(Purpose.SYNCHRONIZATION)
            }
            if (limit == null) proceed() else _stopped.value = StoppedEntry(route, limit)
        }
    }

    fun dismiss() {
        _stopped.value = null
    }
}

/** Opens the import pages of own files from wherever the learner asks for them. */
class OwnBookEntry(private val navController: NavController, private val viewModel: OwnBookEntryViewModel) {
    fun open(route: Any) = viewModel.open(route) { navController.openPage(route) }
}

/**
 * Own files are part of Premium: a guest and an account known to have none see its page at once instead of the import,
 * and the wanted import opens when that page closes with Premium active.
 */
@Composable
fun rememberOwnBookEntry(
    navController: NavController,
    viewModel: OwnBookEntryViewModel = hiltViewModel(),
): OwnBookEntry {
    val stopped by viewModel.stopped.collectAsStateWithLifecycle()
    stopped?.let { entry ->
        PremiumOfferSheet(entry.limit, viewModel::dismiss) { navController.openPage(entry.route) }
    }
    return remember(navController, viewModel) { OwnBookEntry(navController, viewModel) }
}
