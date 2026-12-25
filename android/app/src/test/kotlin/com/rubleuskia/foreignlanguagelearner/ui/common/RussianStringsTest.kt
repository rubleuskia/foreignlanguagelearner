package com.rubleuskia.foreignlanguagelearner.ui.common

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Russian is the default locale (`values/`), so a library that has a string of the same name in its own `values-ru/`
 * wins over the app: "In progress" used to read "Выполняется", the text of Compose for a progress indicator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ru")
class RussianStringsTest {
    @Test
    fun noLibraryReplacesAStringOfTheApp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val own = listOf("src/main/res/values", "../reader/src/main/res/values").flatMap(::strings)
        assertTrue("the resource files were read", own.size > MINIMUM)
        val replaced = own.mapNotNull { (name, text) ->
            val id = context.resources.getIdentifier(name, "string", context.packageName)
            val shown = context.getString(id)
            if (shown == text) null else "$name: $shown instead of $text"
        }
        assertEquals(emptyList<String>(), replaced)
    }

    private fun strings(directory: String): List<Pair<String, String>> =
        checkNotNull(File(directory).listFiles { file -> file.name.startsWith("strings") }).flatMap { file ->
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = document.getElementsByTagName("string")
            (0 until nodes.length).map { index ->
                val node = nodes.item(index) as Element
                node.getAttribute("name") to unescape(node.textContent)
            }
        }

    private fun unescape(text: String): String = text.removeSurrounding("\"").replace(Regex("""\\(.)""")) {
        if (it.groupValues[1] == "n") "\n" else it.groupValues[1]
    }

    private companion object {
        const val MINIMUM = 500
    }
}
