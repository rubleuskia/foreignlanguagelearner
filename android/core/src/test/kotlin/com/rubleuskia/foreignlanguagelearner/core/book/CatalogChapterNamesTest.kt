package com.rubleuskia.foreignlanguagelearner.core.book

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The names the catalog really has; iOS tests the same cases. */
class CatalogChapterNamesTest {
    private fun check(title: String, author: String, vararg names: Pair<String, String>) =
        assertEquals(names.map { it.second }, CatalogChapterNames.short(names.map { it.first }, title, author))

    @Test
    fun `the number, the author and the title are dropped`() {
        check(
            "Robinson Crusoe",
            "Daniel Defoe",
            "01. Daniel Defoe, Robinson Crusoe, Rozdział pierwszy" to "Rozdział pierwszy",
            "21. Daniel Defoe, Robinson Crusoe, Parę dni na lądzie" to "Parę dni na lądzie",
        )
        check(
            "Alicja w Krainie Czarów",
            "Lewis Carroll",
            "01. Lewis  Carroll, Alicja w Krainie Czarów, Przez króliczą norę" to "Przez króliczą norę",
            "02. Lewis Carroll, Alicja w Krainie Czarów, Jezioro łez" to "Jezioro łez",
        )
    }

    @Test
    fun `another spelling of the author is dropped as a common beginning`() {
        for (author in listOf("Molier", "Molière (Molier)")) {
            check(
                "Skąpiec",
                author,
                "01. Molière (Molier), Skąpiec, Akt I" to "Akt I",
                "02. Molière (Molier), Skąpiec, Akt II" to "Akt II",
            )
        }
    }

    @Test
    fun `the part of a book is dropped when all its chapters name it`() {
        check(
            "Chłopi, Część pierwsza - Jesień",
            "Władysław Stanisław Reymont",
            "01. Władysław Stanisław Reymont, Chłopi, Chłopi, Część pierwsza - Jesień, Rozdział 1" to "Rozdział 1",
            "02. Władysław Stanisław Reymont, Chłopi, Chłopi, Część pierwsza - Jesień, Rozdział 2" to "Rozdział 2",
        )
    }

    @Test
    fun `a single chapter keeps the title`() {
        check("Katarynka", "Bolesław Prus", "Bolesław Prus, Katarynka" to "Katarynka")
        check(
            "Wina",
            "Krzysztof Kamil Baczyński",
            "Krzysztof Kamil Baczyński, 1942, 1943, 1944, Wina" to "Wina",
        )
        check("Book", "Author", "Chapter 1" to "Chapter 1")
    }

    @Test
    fun `names without a repetition stay as they are`() {
        assertEquals(emptyList<String>(), CatalogChapterNames.short(emptyList(), "Book", "Author"))
        val joined = listOf("Author, Book, I / Author, Book, II", "Author, Book, III / Author, Book, IV")
        assertEquals(joined, CatalogChapterNames.short(joined, "Book", "Author"))
        check("Book", "Author", "1. One" to "One", "2. Two" to "Two")
        check("Book", "Author", "1. One" to "1. One", "Two" to "Two")
    }

    @Test
    fun `a chapter named by its number is not numbered again`() {
        assertEquals(listOf("1", "2"), CatalogChapterNames.numbered(listOf("1", "2")))
        assertEquals(listOf("1. Stopka", "2. 1"), CatalogChapterNames.numbered(listOf("Stopka", "1")))
    }
}
