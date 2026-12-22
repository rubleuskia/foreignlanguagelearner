package com.rubleuskia.foreignlanguagelearner.core.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GraphemeBoundariesTests {
    private fun clusters(text: String): List<String> {
        val result = ArrayList<String>()
        var index = 0
        while (index < text.length) {
            val end = GraphemeBoundaries.clusterEnd(text, index)
            result.add(text.substring(index, end))
            index = end
        }
        return result
    }

    @Test
    fun testClustersMatchSwiftCharacters() {
        val family = "👨‍👩‍👧‍👦"
        assertEquals(listOf("A", family, "B"), clusters("A${family}B"))
        assertEquals(listOf("e\u0301", "x"), clusters("e\u0301x"))
        assertEquals(listOf("👍🏽", "🇵🇱", "🇷🇺", "a"), clusters("👍🏽🇵🇱🇷🇺a"))
        assertEquals(listOf("\r\n", "a", "\n"), clusters("\r\na\n"))
        assertEquals(listOf("❤️", "z"), clusters("❤️z"))
        assertEquals(listOf("ż", "ó", "ł", "ć"), clusters("żółć"))
    }

    @Test
    fun testBoundariesRejectSurrogateHalvesAndJoinerInteriors() {
        val text = "A😀B"
        assertTrue(GraphemeBoundaries.isBoundary(text, 0))
        assertTrue(GraphemeBoundaries.isBoundary(text, 1))
        assertFalse(GraphemeBoundaries.isBoundary(text, 2))
        assertTrue(GraphemeBoundaries.isBoundary(text, 3))
        assertTrue(GraphemeBoundaries.isBoundary(text, 4))
        assertFalse(GraphemeBoundaries.isBoundary(text, 5))
        val family = "A👨‍👩‍👧‍👦B"
        for (offset in 2 until 12) assertFalse(GraphemeBoundaries.isBoundary(family, offset), "$offset")
        assertTrue(GraphemeBoundaries.isBoundary(family, 12))
        assertFalse(GraphemeBoundaries.isBoundary("Ae\u0301B", 2))
    }
}
