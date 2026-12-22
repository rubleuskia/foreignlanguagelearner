package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.data.di.ProfileEntryPoint
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The active profile's services for view models, which live in Hilt's view-model component and cannot inject
 * profile-scoped bindings directly. A screen exists only while a profile is open, so a missing one is a bug.
 */
@Singleton
class ProfileServices @Inject constructor(private val manager: ProfileScopeManager) {
    val entry: ProfileEntryPoint
        get() = checkNotNull(manager.active.value?.entry) { "No profile is open" }
}
