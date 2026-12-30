package com.rubleuskia.foreignlanguagelearner.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The Android app shows no Apple wording where the platform differs: the iOS strings are the source of the
 * resources, so a screen must pick an Android-only string when the iOS one names Apple's language packs. Apple is
 * named legitimately only where the account is Apple's: "Sign in with Apple" and what to do at Apple after such an
 * account is deleted.
 */
class AndroidWordingTest {
    private val sources = File("src/main/kotlin")
    private val resources = File("src/main/res")

    @Test fun noScreenShowsAppleWordingOutsideTheAppleAccount() {
        val offending = usedTexts().filter { (name, text) -> name !in APPLE_ACCOUNT && text.contains("Apple") }
        assertEquals(emptyList<Pair<String, String>>(), offending)
    }

    /**
     * The iOS toolbar has a ✓ button where Android has the ⋮ menu (R2-AND2-10), and the days of activity are marked
     * with the accent, which is not green (R2-AND2-11).
     */
    @Test fun noScreenNamesAButtonOrAColourItDoesNotShow() {
        val words = listOf("✓", "green", "зелён", "zielon")
        val offending = usedTexts().filter { (_, text) -> words.any { text.contains(it, ignoreCase = true) } }
        assertEquals(emptyList<Pair<String, String>>(), offending)
    }

    /** R3-AND2-12: a key written in Russian has no English text unless the English file gives it one. */
    @Test fun theEnglishInterfaceHasNoRussianTexts() {
        val english = File(resources, "values-en").listFiles().orEmpty().flatMap(::strings)
        val offending = english.filter { (_, text) -> CYRILLIC.containsMatchIn(text) && text != "Русский" }
        assertEquals(emptyList<Pair<String, String>>(), offending)
    }

    private fun usedTexts(): List<Pair<String, String>> {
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
        return files.flatMap { file: File -> strings(file) }.filter { (name, _) -> name in used }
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
        val CYRILLIC = Regex("[а-яё]", RegexOption.IGNORE_CASE)
        val USAGE = Regex("""R\.string\.(\w+)""")

        /** The texts of the sign-in with Apple, which Android offers next to Google. */
        val APPLE_ACCOUNT = setOf("sign_in_with_apple", "android_apple_account_deleted")
    }
}
