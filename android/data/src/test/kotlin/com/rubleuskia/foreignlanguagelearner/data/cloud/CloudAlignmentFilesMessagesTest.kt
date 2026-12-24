package com.rubleuskia.foreignlanguagelearner.data.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Every check message of the cloud alignment files is an iOS key, so the wizard shows it in the interface language. */
class CloudAlignmentFilesMessagesTest {
    @Test fun everyMessageIsALocalizableKey() {
        val keys = Json.parseToJsonElement(File("../../tools/android-strings/keys.json").readText()).jsonObject.keys
        assertEquals(emptyList<String>(), CloudAlignmentFiles.Messages.all.filterNot { it in keys })
    }
}
