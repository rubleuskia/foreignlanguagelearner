package com.rubleuskia.foreignlanguagelearner.catalog

import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the app running while a book is on its way into the library. Without it Android takes the network away from an
 * app a few seconds after its screen is left or turned off, and the download has to start again from nothing.
 * Every [begin] has its [end], also when the download fails or is cancelled.
 */
interface DownloadKeeper {
    fun begin()

    fun end()
}

/** One foreground service, [DownloadService], for all downloads under way. */
@Singleton
class ForegroundDownloads @Inject constructor(@ApplicationContext private val context: Context) : DownloadKeeper {
    private var active = 0

    @Synchronized
    override fun begin() {
        active += 1
        if (active > 1) return
        // Not `startForegroundService`: it owes the system a notification even when the download ends at once. A tap is
        // needed to download, so the app is in the foreground; when it is no longer, the download goes on unprotected.
        runCatching { context.startService(Intent(context, DownloadService::class.java)) }
            .onFailure { Log.w(TAG, "The download is not kept in the background", it) }
    }

    @Synchronized
    override fun end() {
        active -= 1
        if (active == 0) context.stopService(Intent(context, DownloadService::class.java))
    }

    private companion object {
        const val TAG = "Downloads"
    }
}
