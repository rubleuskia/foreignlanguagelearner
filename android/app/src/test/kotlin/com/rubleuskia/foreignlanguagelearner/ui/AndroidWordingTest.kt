package com.rubleuskia.foreignlanguagelearner.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The Android app shows no Apple wording where the platform differs: the iOS strings are the source of the
 * resources, so a screen must pick an Android-only string when the iOS one names Apple's language packs. Apple is
 * named legitimately only in the Premium texts (App Store subscriptions).
 */
class AndroidWordingTest {
    private val sources = File("src/main/kotlin")
    private val resources = File("src/main/res")

    @Test fun noScreenShowsAppleWordingOutsideThePremiumTexts() {
        val used = sources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file -> USAGE.findAll(file.readText()).map { it.groupValues[1] } }
            .toSet()
        val folders: List<File> = resources.listFiles { folder: File ->
            folder.name.startsWith(
                "values",
            )
        }.orEmpty().toList()
        val files: List<File> = folders.flatMap { folder: File ->
            folder.listFiles { file: File -> file.extension == "xml" && file.name.startsWith("strings") }.orEmpty().toList()
        }
        val texts: List<Pair<String, String>> = files.flatMap { file: File -> strings(file) }
        val offending = texts.filter { (name, text) -> name in used && name !in PREMIUM && text.contains("Apple") }
        assertEquals(emptyList<Pair<String, String>>(), offending)
    }

    private fun strings(file: File): List<Pair<String, String>> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val elements = document.getElementsByTagName("string")
        return (0 until elements.length).map { index ->
            val element = elements.item(index)
            element.attributes.getNamedItem("name").nodeValue to element.textContent
        }
    }

    private companion object {
        val USAGE = Regex("""R\.string\.(\w+)""")

        /** Premium is sold through the stores; its texts name the App Store on iOS and Google Play here. */
        val PREMIUM = setOf<String>()
    }
}
