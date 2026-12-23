package com.rubleuskia.foreignlanguagelearner.core.text

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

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

    @TestFactory
    fun testClustersMatchSwiftCharacters(): List<DynamicTest> {
        val family = "👨‍👩‍👧‍👦"
        return TestCases.of(
            "testClustersMatchSwiftCharacters",
            listOf(
                "A${family}B" to listOf("A", family, "B"),
                "e\u0301x" to listOf("e\u0301", "x"),
                "👍🏽🇵🇱🇷🇺a" to listOf("👍🏽", "🇵🇱", "🇷🇺", "a"),
                "\r\na\n" to listOf("\r\n", "a", "\n"),
                "❤️z" to listOf("❤️", "z"),
                "żółć" to listOf("ż", "ó", "ł", "ć"),
            ),
            label = { it.first },
        ) { (text, expected) -> assertEquals(expected, clusters(text)) }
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
