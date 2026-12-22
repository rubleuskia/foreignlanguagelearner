package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences

/**
 * Settings that belong to one profile (`source-language.*`, `learning.*`, `onboarding.*` on iOS), stored in
 * `ProfileDefaults.preferences_pb` inside the profile's own root so they move with the guest's data.
 * The typed accessors arrive with the features that need them.
 */
class ProfileSettings(val store: DataStore<Preferences>)
