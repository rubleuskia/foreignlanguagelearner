package com.rubleuskia.foreignlanguagelearner.core.json

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.random.Random

class SecondsSince2001SerializerTests {
    /** About half of all milliseconds have no exact `Double` of seconds and read a hair below themselves. */
    @Test
    fun testEveryMillisecondSurvivesTheRoundTripThroughSeconds() {
        val random = Random(2_001)
        repeat(10_000) {
            val date = Instant.ofEpochMilli(random.nextLong(0, 4_000_000_000_000))
            val read = SecondsSince2001Serializer.fromSeconds(SecondsSince2001Serializer.toSeconds(date))
            assertEquals(date, read)
            assertEquals(date.toEpochMilli(), read.toEpochMilli())
        }
    }

    /** The same table is in `BackupDatesTests` on iOS: both platforms round the same number to the same millisecond. */
    @Test
    fun testRoundsToTheNearestMillisecondLikeIOS() {
        val table = mapOf(
            820_000_000.269_999_981 to 270L,
            820_000_000.270_4 to 270L,
            820_000_000.270_6 to 271L,
            820_000_000.999_7 to 1_000L,
            820_000_000.0 to 0L,
        )
        val second = Instant.ofEpochSecond(SecondsSince2001Serializer.REFERENCE_EPOCH_SECONDS + 820_000_000)
        for ((seconds, millis) in table) {
            assertEquals(second.plusMillis(millis), SecondsSince2001Serializer.fromSeconds(seconds), "$seconds")
            assertEquals(
                820_000_000 + millis / 1_000.0,
                SecondsSince2001Serializer.toSeconds(SecondsSince2001Serializer.fromSeconds(seconds)),
            )
        }
        assertEquals(820_000_000.271, SecondsSince2001Serializer.toSeconds(second.plusNanos(270_600_000)))
    }

    @Test
    fun testKeepsDistantDatesAndRejectsNumbersThatAreNotDates() {
        for (date in listOf(SwiftDate.DISTANT_PAST, Instant.EPOCH)) {
            assertEquals(date, SecondsSince2001Serializer.fromSeconds(SecondsSince2001Serializer.toSeconds(date)))
        }
        for (seconds in listOf(Double.NaN, Double.POSITIVE_INFINITY, 1e300)) {
            assertThrows(IllegalArgumentException::class.java) { SecondsSince2001Serializer.fromSeconds(seconds) }
        }
    }
}
