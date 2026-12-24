package com.rubleuskia.foreignlanguagelearner.data.importing

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.book.BookImportException
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.FileNotFoundException

/** R3-AND1-07: a picked document that is gone. */
@RunWith(RobolectricTestRunner::class)
class ImportSourceTest {
    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val uri = Uri.parse("content://documents/book.txt")

    @Test
    fun aDocumentThatIsGoneIsReportedWithoutTheReasonOfTheSystem() {
        for (reason in listOf(SecurityException("Permission Denial: reading $uri"), FileNotFoundException("$uri"))) {
            shadowOf(resolver).registerInputStreamSupplier(uri) { throw reason }
            val failure = assertThrows(BookImportException::class.java) { ImportSource.of(resolver, uri).open() }
            assertEquals(LocalizableMessage("Could not open selected file."), failure.text)
        }
    }
}
