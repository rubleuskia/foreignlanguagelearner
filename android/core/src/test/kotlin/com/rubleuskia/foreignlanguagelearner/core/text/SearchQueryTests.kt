package com.rubleuskia.foreignlanguagelearner.core.text

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Mirrors `SearchQueryTests.swift`: both platforms find the same books and phrases. */
class SearchQueryTests {
    /** R3-AND1-01: "ł" has no decomposition, so removing the marks alone does not reach it. */
    @Test fun caseAndDiacriticsDoNotMatter() {
        val pairs = listOf(
            "laka" to "Łąka o świcie",
            "ŁĄKA" to "laka",
            "maly ksiaze" to "Mały Książę",
            "ksiezyc" to "Żaba i księżyc",
            "dzien" to "Dzień dobry",
            "Exupery" to "Antoine de Saint-Exupéry",
            "ёлка" to "Елка",
            "i" to "I",
        )
        for ((query, text) in pairs) assertTrue(SearchQuery(query).matches(text), "$query finds $text")
        assertFalse(SearchQuery("laka").matches("Lalka"))
    }

    /** R4-PAR-03: letters that iOS folds although Unicode does not decompose them, and those both sides keep apart. */
    @Test fun aLetterIsFoundByWhatStandsForIt() {
        val pairs = listOf(
            "strasse" to "Straße",
            "STRASSE" to "Straße",
            "straße" to "Strasse",
            "weiß" to "WEISS",
            "GROẞ" to "groß",
            "ΛΟΓΟΣ" to "λόγος και",
            "μουσ" to "Μοῦς",
            "senor" to "El señor",
            "garcon" to "Le garçon",
            "perche" to "Perché no",
            "uber" to "Über den Wolken",
            "fin" to "ﬁn",
            "abc" to "ＡＢＣ",
        )
        for ((query, text) in pairs) assertTrue(SearchQuery(query).matches(text), "$query finds $text")
        for ((query, text) in listOf("o" to "ø", "ae" to "æ", "oe" to "œ", "d" to "đ", "i" to "ı", "ss" to "s")) {
            assertFalse(SearchQuery(query).matches(text), "$query does not find $text")
        }
    }

    /** The marks of a name may be stored apart from their letters, as macOS writes them in file names. */
    @Test fun theUnicodeFormDoesNotMatter() {
        assertTrue(SearchQuery("książę").matches("Mały Ksia\u0328z\u0307e\u0328"))
        assertTrue(SearchQuery("ksia\u0328z").matches("Mały Książę"))
    }

    /** R3-AND1-02 */
    @Test fun spacesAroundTheQueryDoNotMatter() {
        assertTrue(SearchQuery(" lalka \n").matches("Lalka"))
        assertTrue(SearchQuery("mały książę").matches("Mały Książę"))
        assertFalse(SearchQuery("małyksiążę").matches("Mały Książę"), "A space inside the query is a part of it")
    }

    @Test fun spacesAloneAreNotAQuery() {
        for (text in listOf("", "  ")) {
            assertTrue(SearchQuery(text).isEmpty)
            assertTrue(SearchQuery(text).matches("Lalka"))
        }
    }
}
