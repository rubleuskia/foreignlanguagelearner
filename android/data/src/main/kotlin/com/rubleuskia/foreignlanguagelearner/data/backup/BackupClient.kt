package com.rubleuskia.foreignlanguagelearner.data.backup

/**
 * Which build writes a backup, for the dictionary document's diagnostics: the app version as "name (code)" and the
 * OS as "Android <release>", the way the iOS app records "version (build)" and the iOS version. The app module
 * provides it; the data module does not know the build.
 */
data class BackupClient(val appVersion: String, val operatingSystem: String) {
    companion object {
        val UNKNOWN = BackupClient("unknown", "unknown")
    }
}
