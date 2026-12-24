package com.rubleuskia.foreignlanguagelearner.catalog

/** What the process-lifecycle poller drives on the catalog model (`CatalogService.poll` on iOS). */
interface CatalogPolling {
    /** Refreshes every unfinished import and downloads the ones of this session that succeeded. */
    suspend fun poll()

    /** Finished imports now wait for the user: the app left the foreground. */
    fun suspendAutomaticDownloads()
}
