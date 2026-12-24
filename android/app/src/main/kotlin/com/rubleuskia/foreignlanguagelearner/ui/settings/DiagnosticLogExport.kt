package com.rubleuskia.foreignlanguagelearner.ui.settings

import android.content.ContentResolver
import android.net.Uri
import com.rubleuskia.foreignlanguagelearner.network.diagnostics.DiagnosticLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

/** `ExportLogsButton`: the contextual-translation log, encoded as on iOS, written into the document the user chose. */
class DiagnosticLogExport @Inject constructor(private val log: DiagnosticLog) {
    @Throws(IOException::class)
    suspend fun write(resolver: ContentResolver, target: Uri) {
        val bytes = log.export()
        withContext(Dispatchers.IO) {
            resolver.openOutputStream(target, "wt")?.use { it.write(bytes) }
                ?: throw IOException("Cannot write the diagnostic log.")
        }
    }
}
