package com.rubleuskia.foreignlanguagelearner.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import java.io.File

/**
 * The device DataStore behind [DeviceSettings], one per process: DataStore refuses a second instance on the same
 * file ("There are multiple DataStores active for the same file"), and Hilt builds a new singleton component for
 * every instrumented test, so the store is kept here rather than in the component. Tests that construct their own
 * [DeviceSettings] over a temporary file do not come through here.
 */
object DeviceDataStore {
    private val stores = HashMap<File, DataStore<Preferences>>()

    /** The store of `device.preferences_pb` in the app's files directory, created on first use. */
    fun of(context: Context): DataStore<Preferences> = of(File(context.filesDir, DeviceSettings.FILE_NAME))

    @Synchronized
    fun of(file: File): DataStore<Preferences> = stores.getOrPut(file.absoluteFile) {
        PreferenceDataStoreFactory.create { file.absoluteFile }
    }
}
