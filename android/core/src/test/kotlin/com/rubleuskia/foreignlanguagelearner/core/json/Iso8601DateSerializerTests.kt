package com.rubleuskia.foreignlanguagelearner.core.json

import com.rubleuskia.foreignlanguagelearner.core.TestCases
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.time.Instant

class Iso8601DateSerializerTests {
    @Test
    fun testWritesThreeRoundedFractionDigitsInUTC() {
        assertEquals("1970-01-01T00:01:40.125Z", Iso8601DateSerializer.format(Instant.ofEpochMilli(100_125)))
        assertEquals("2026-10-17T19:03:54.000Z", Iso8601DateSerializer.format(Instant.parse("2026-10-17T19:03:54Z")))
        assertEquals(
            "2026-10-17T19:03:55.000Z",
            Iso8601DateSerializer.format(Instant.parse("2026-10-17T19:03:54Z").plusNanos(999_600_000)),
        )
        assertEquals(
            "2026-10-17T19:03:54.124Z",
            Iso8601DateSerializer.format(Instant.parse("2026-10-17T19:03:54Z").plusNanos(123_500_000)),
        )
    }

    @Test
    fun testReadsFractionalAndWholeSecondsWithZuluOrOffset() {
        assertEquals(Instant.ofEpochMilli(100_125), Iso8601DateSerializer.parse("1970-01-01T00:01:40.125Z"))
        assertEquals(Instant.ofEpochSecond(100), Iso8601DateSerializer.parse("1970-01-01T00:01:40Z"))
        assertEquals(
            Instant.ofEpochSecond(100, 123_456_000),
            Iso8601DateSerializer.parse("1970-01-01T00:01:40.123456Z"),
        )
        assertEquals(Instant.ofEpochSecond(100 - 7_200), Iso8601DateSerializer.parse("1970-01-01T00:01:40+02:00"))
        assertEquals(
            Instant.ofEpochSecond(100 + 3_600),
            Iso8601DateSerializer.parse("1970-01-01T00:01:40.5-01:00").minusMillis(500),
        )
    }

    @TestFactory
    fun testRejectsOtherShapes() = TestCases.of(
        "testRejectsOtherShapes",
        listOf(
            "1970-01-01 00:01:40Z",
            "1970-01-01T00:01:40",
            "1970-01-01T00:01:40.1234567Z",
            "1970-13-01T00:01:40Z",
            "",
        ),
    ) { text ->
        assertNull(Iso8601DateSerializer.parseOrNull(text), text)
        assertThrows(SerializationException::class.java) { Iso8601DateSerializer.parse(text) }
    }
}
