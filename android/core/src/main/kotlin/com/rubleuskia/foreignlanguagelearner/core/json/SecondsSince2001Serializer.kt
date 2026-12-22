package com.rubleuskia.foreignlanguagelearner.core.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Instant
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Swift's default `Date` coding: a `Double` of seconds since 2001-01-01T00:00:00Z
 * (`timeIntervalSinceReferenceDate`). Used by the library backup, the activity cache and the
 * learning checkpoint, which iOS writes with a plain `JSONEncoder()`.
 */
object SecondsSince2001Serializer : KSerializer<Instant> {
    /** `Date.timeIntervalSinceReferenceDate` of the Unix epoch, negated: 2001-01-01 in Unix seconds. */
    const val REFERENCE_EPOCH_SECONDS: Long = 978_307_200L
    private const val NANOS_PER_SECOND = 1_000_000_000.0

    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("SecondsSince2001", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeDouble(toSeconds(value))

    override fun deserialize(decoder: Decoder): Instant = fromSeconds(decoder.decodeDouble())

    fun toSeconds(value: Instant): Double =
        (value.epochSecond - REFERENCE_EPOCH_SECONDS).toDouble() + value.nano / NANOS_PER_SECOND

    fun fromSeconds(seconds: Double): Instant {
        require(seconds.isFinite()) { "Date must be finite." }
        val whole = floor(seconds)
        val nanos = ((seconds - whole) * NANOS_PER_SECOND).roundToLong()
        return Instant.ofEpochSecond(whole.toLong() + REFERENCE_EPOCH_SECONDS, nanos)
    }
}
