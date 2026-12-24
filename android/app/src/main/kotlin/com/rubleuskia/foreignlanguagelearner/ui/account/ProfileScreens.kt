package com.rubleuskia.foreignlanguagelearner.ui.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.openPlaces
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.yield
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Everything on screen that works on the open profile. A screen keeps queries and services of its profile, so
 * [AccountModel] takes all of them away before it closes the profile, as iOS drops the `ProfileSession`. Main thread only.
 */
interface ProfileScreens {
    /** Returns when the screens are gone and their view models are cleared; "Switching account…" shows instead. */
    suspend fun close()

    /** Builds the screens anew on the profile that is open now. */
    fun open()
}

@Singleton
class ShownProfileScreens @Inject constructor() : ProfileScreens {
    /** Compose state, not a flow: no composition after a change can still build a screen of the closing profile. */
    var shown by mutableStateOf(true)
        private set

    private val hosts = mutableSetOf<ProfileScreensHost>()

    fun add(host: ProfileScreensHost) {
        hosts += host
    }

    fun remove(host: ProfileScreensHost) {
        hosts -= host
    }

    override suspend fun close() {
        val current = hosts.toList()
        current.forEach { it.rememberPlaces() }
        shown = false
        current.forEach { it.awaitGone() }
        // A cleared reader posts the save of its last position to this thread; it must reach the profile before the close.
        yield()
    }

    override fun open() {
        shown = true
    }
}

/** The screens of one activity: it outlives a rotation, its [store] of view models only the profile. */
@HiltViewModel
class ProfileScreensHost @Inject constructor(
    private val handle: SavedStateHandle,
    val screens: ShownProfileScreens,
) : ViewModel() {
    private class Composition(val navigation: NavHostController, val lifecycle: Lifecycle)

    private val composition = MutableStateFlow<Composition?>(null)
    private var places: List<Any> = emptyList()

    val store = ViewModelStore()

    /** Grows with every account change, and survives the process, so what a screen saved never reaches another profile. */
    var visit by mutableStateOf(handle[VISIT] ?: 0)
        private set

    init {
        screens.add(this)
    }

    fun composed(navigation: NavHostController, lifecycle: Lifecycle) {
        composition.value = Composition(navigation, lifecycle)
    }

    fun disposed() {
        composition.value = null
    }

    fun rememberPlaces() {
        places = composition.value?.navigation?.openPlaces().orEmpty()
    }

    /** The pages to open again, once. */
    fun takePlaces(): List<Any> = places.also { places = emptyList() }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun awaitGone() {
        // A stopped activity composes nothing until it returns, and nobody can touch what it still holds.
        composition
            .flatMapLatest { it?.lifecycle?.currentStateFlow ?: flowOf(Lifecycle.State.DESTROYED) }
            .map { it.isAtLeast(Lifecycle.State.STARTED) }
            .first { visible -> !visible }
        store.clear()
        visit += 1
        handle[VISIT] = visit
    }

    override fun onCleared() {
        screens.remove(this)
        store.clear()
    }

    private companion object {
        const val VISIT = "profile-visit"
    }
}

/** The factory of the activity over the [viewModelStore] of the profile. */
private class ProfileViewModelOwner(
    override val viewModelStore: ViewModelStore,
    activity: HasDefaultViewModelProviderFactory,
) : ViewModelStoreOwner, HasDefaultViewModelProviderFactory by activity

/** Shows [content] for the open profile and "Switching account…" while there is none. */
@Composable
fun ProfileContent(host: ProfileScreensHost = hiltViewModel(), content: @Composable (NavHostController) -> Unit) {
    if (!host.screens.shown) {
        SwitchingAccount()
        return
    }
    val activity = LocalViewModelStoreOwner.current as HasDefaultViewModelProviderFactory
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    key(host.visit) {
        val owner = remember(host, activity) { ProfileViewModelOwner(host.store, activity) }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
            val navigation = rememberNavController()
            DisposableEffect(host, navigation, lifecycle) {
                host.composed(navigation, lifecycle)
                onDispose { host.disposed() }
            }
            content(navigation)
            LaunchedEffect(host, navigation) { host.takePlaces().forEach { navigation.navigate(it) } }
        }
    }
}

@Composable
private fun SwitchingAccount() {
    Surface(Modifier.fillMaxSize().testTag("account.switching"), color = MaterialTheme.colorScheme.background) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Text(stringResource(R.string.switching_account))
        }
    }
}
