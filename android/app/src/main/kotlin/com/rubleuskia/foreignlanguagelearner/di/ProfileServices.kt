package com.rubleuskia.foreignlanguagelearner.di

import com.rubleuskia.foreignlanguagelearner.data.di.ProfileEntryPoint
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The active profile's services for view models, which live in Hilt's view-model component and cannot inject
 * profile-scoped bindings directly. A screen exists only while a profile is open (`ProfileScreens`), so only work it left
 * behind can find none, and ends as cancelled.
 */
@Singleton
class ProfileServices @Inject constructor(private val manager: ProfileScopeManager) {
    val entry: ProfileEntryPoint
        get() = manager.requireActive().entry

    /** Last work of a screen that is going away: a profile that closes waits for it. */
    fun finishLater(block: suspend (ProfileEntryPoint) -> Unit) {
        manager.finishLater(block)
    }
}
