package com.rubleuskia.foreignlanguagelearner.ui.settings

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.network.diagnostics.DiagnosticLog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

/** `ExportLogsButton`: what `DiagnosticLog.export` encodes lands in the chosen document; a failure surfaces. */
@RunWith(RobolectricTestRunner::class)
class DiagnosticLogExportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun theExportedLogIsWrittenIntoTheDocument() = runBlocking {
        val log = DiagnosticLog(File(folder.root, "context-log.json"))
        log.record(DiagnosticLog.Entry(event = "hello"))
        val target = File(folder.root, "language-learner-logs.json")
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        DiagnosticLogExport(log).write(resolver, Uri.fromFile(target))
        assertEquals(log.export().toList(), target.readBytes().toList())
        assertTrue(target.readText().contains("hello"))
    }

    @Test fun aDocumentThatCannotBeOpenedFails() {
        val log = DiagnosticLog(File(folder.root, "context-log.json"))
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        val error = runCatching {
            runBlocking { DiagnosticLogExport(log).write(resolver, Uri.parse("content://nowhere/logs")) }
        }.exceptionOrNull()
        assertTrue(error.toString(), error is IOException || error is SecurityException)
    }
}
