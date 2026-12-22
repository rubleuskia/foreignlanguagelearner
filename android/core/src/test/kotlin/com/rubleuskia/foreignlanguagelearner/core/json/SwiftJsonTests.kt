package com.rubleuskia.foreignlanguagelearner.core.json

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.UUID

class SwiftJsonTests {
    @Serializable
    private data class Sample(
        val b: Int,
        @kotlinx.serialization.SerialName("B") val upperB: Int,
        val a: Int,
        val aa: Int,
        @kotlinx.serialization.SerialName("a_b") val aUnderscoreB: Int,
        val ab: Int,
        val empty: List<Int>,
        val obj: Map<String, Int>,
        val nested: List<List<Int>>,
        val d: List<Double>,
        val s: String,
        val opt: Int?,
        val url: String,
        @Serializable(with = UuidSerializer::class) val id: UUID,
    )

    private val sample = Sample(
        b = 1,
        upperB = 2,
        a = 3,
        aa = 4,
        aUnderscoreB = 5,
        ab = 6,
        empty = emptyList(),
        obj = emptyMap(),
        nested = listOf(listOf(1, 2), emptyList()),
        d = listOf(
            2.0, 1.5, 1e16, 1e15, 0.0001, 0.00001, 788918400.123456, 1.0 / 3.0, -0.0, 123456789012345680.0, 1e-7, 5e-324,
            1.7976931348623157e308, 100.0, 0.1 + 0.2,
        ),
        s = "a/b \"q\" \u0001\t\n é 🌍 \u2028",
        opt = null,
        url = "https://x/y",
        id = UUID.fromString("0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9"),
    )

    // Captured from JSONEncoder with [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes] on iOS 18.
    private val pretty = """
        {
          "B" : 2,
          "a" : 3,
          "a_b" : 5,
          "aa" : 4,
          "ab" : 6,
          "b" : 1,
          "d" : [
            2,
            1.5,
            1e+16,
            1000000000000000,
            0.0001,
            1e-05,
            788918400.123456,
            0.3333333333333333,
            -0,
            1.2345678901234568e+17,
            1e-07,
            5e-324,
            1.7976931348623157e+308,
            100,
            0.30000000000000004
          ],
          "empty" : [

          ],
          "id" : "0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F9",
          "nested" : [
            [
              1,
              2
            ],
            [

            ]
          ],
          "obj" : {

          },
          "s" : "a/b \"q\" \u0001\t\n é 🌍 ${'\u2028'}",
          "url" : "https://x/y"
        }
    """.trimIndent().replace("\u0001", "\\u0001").replace("\t", "\\t").replace("\n é", "\\n é")

    @Test
    fun testPrettyPrintedSortedOutputMatchesSwift() {
        assertEquals(pretty, SwiftJson.encode(Sample.serializer(), sample))
    }

    @Test
    fun testCompactOutputMatchesSwift() {
        val expected = """{"B":2,"a":3,"a_b":5,"aa":4,"ab":6,"b":1,"d":[2,1.5,1e+16,1000000000000000,0.0001,1e-05,788918400.123456,""" +
            """0.3333333333333333,-0,1.2345678901234568e+17,1e-07,5e-324,1.7976931348623157e+308,100,0.30000000000000004],""" +
            """"empty":[],"id":"0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F9","nested":[[1,2],[]],"obj":{},""" +
            """"s":"a/b \"q\" \u0001\t\n é 🌍 ${'\u2028'}","url":"https://x/y"}"""
        assertEquals(
            expected,
            SwiftJson.encode(Sample.serializer(), sample, SwiftJson.Format(sortedKeys = true, escapesSlashes = false)),
        )
        assertEquals(
            """{"u":"a\/b"}""",
            SwiftJson.encode(
                MapSerializer(String.serializer(), String.serializer()),
                mapOf("u" to "a/b"),
                SwiftJson.Format.compact,
            ),
        )
    }

    @Test
    fun testExplicitNullsAndDeclarationOrder() {
        @Serializable
        data class Row(val z: Int?, val a: Int?)
        assertEquals(
            """{"z":null,"a":1}""",
            SwiftJson.encode(Row.serializer(), Row(null, 1), SwiftJson.Format(explicitNulls = true)),
        )
        assertEquals("""{"a":1}""", SwiftJson.encode(Row.serializer(), Row(null, 1), SwiftJson.Format.compact))
        assertEquals(Row(null, 1), SwiftJson.decode(Row.serializer(), """{"z":null,"a":1}"""))
        assertEquals(Row(null, 1), SwiftJson.decode(Row.serializer(), """{"a":1}"""))
    }

    @Test
    fun testUuidsRoundTripInAnyCaseButWriteUpperCase() {
        val id = UUID.fromString("0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9")
        assertEquals(id, UuidSerializer.parse("0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F9"))
        assertEquals(id, UuidSerializer.parse("0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9"))
        assertNull(UuidSerializer.parseOrNull("0a1b2c3d4e5f6071-8293-a4b5c6d7e8f9"))
        assertNull(UuidSerializer.parseOrNull("1-2-3-4-5"))
        assertEquals("0A1B2C3D-4E5F-6071-8293-A4B5C6D7E8F9", UuidSerializer.format(id))
    }

    @Test
    fun testNumberFormattingFollowsSwiftDescription() {
        assertEquals("0", SwiftNumber.format(0.0))
        assertEquals("-0", SwiftNumber.format(-0.0))
        assertEquals("42", SwiftNumber.format(42.0))
        assertEquals("-2.5", SwiftNumber.format(-2.5))
        assertEquals("1e+16", SwiftNumber.format(1e16))
        assertEquals("9999999999999998", SwiftNumber.format(9999999999999998.0))
        assertEquals("0.0001", SwiftNumber.format(0.0001))
        assertEquals("1e-05", SwiftNumber.format(0.00001))
        assertEquals("1.5e-07", SwiftNumber.format(1.5e-7))
        assertEquals("2.2250738585072014e-308", SwiftNumber.format(java.lang.Double.MIN_NORMAL))
        assertEquals("778525200.5", SwiftNumber.format(778525200.5))
    }
}
