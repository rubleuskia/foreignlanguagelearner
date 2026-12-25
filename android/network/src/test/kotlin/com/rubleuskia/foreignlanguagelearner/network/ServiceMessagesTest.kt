package com.rubleuskia.foreignlanguagelearner.network

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentClient
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackLimitException
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackService
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportService
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every message a network service can fail with is an English iOS key: the UI localizes it through
 * `tools/android-strings/keys.json` (`Localize.text`), so a message that is not a key would show in English.
 */
class ServiceMessagesTest {
    private val keys: Set<String> = Json.parseToJsonElement(File("../../tools/android-strings/keys.json").readText())
        .jsonObject.keys

    @Test fun everyServiceMessageIsALocalizableKey() {
        val messages = buildList {
            addAll(HttpFailure.entries.map { it.userMessage })
            addAll(AccountSessionError.entries.map { it.userMessage })
            addAll(ContextAnalysisError.entries.map { it.userMessage })
            add(BuiltinLibraryService.UNAVAILABLE)
            add(BuiltinLibraryService.UNAVAILABLE_WITH_STATUS)
            add(BuiltinLibraryService.CATALOG_CHANGED)
            add(SyncReportService.NOT_SENT_WITH_STATUS)
            add(FeedbackService.NOT_SENT)
            add(FeedbackService.NOT_LOADED)
            add(FeedbackLimitException.MESSAGE)
            addAll(
                listOf(
                    BookDownloadException.InvalidAddress(),
                    BookDownloadException.InvalidMetadata(),
                    BookDownloadException.DownloadFailed(),
                    BookDownloadException.DamagedFile(),
                ).map { checkNotNull(it.message) },
            )
            add(CloudAlignmentClient.UNAVAILABLE)
            add(CloudAlignmentClient.INVALID_CURSOR_MESSAGE)
            addAll(CloudAlignmentClient.messages.values)
            add(CloudAlignmentClient.CATALOG_TOO_LARGE)
            addAll(LibraryLimit.entries.map { it.userMessage })
        }
        assertEquals(emptyList<String>(), messages.filterNot { it in keys })
    }
}
