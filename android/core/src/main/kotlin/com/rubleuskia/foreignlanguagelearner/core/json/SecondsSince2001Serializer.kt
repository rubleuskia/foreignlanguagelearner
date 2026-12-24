package com.rubleuskia.foreignlanguagelearner.core.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Swift's default `Date` coding: a `Double` of seconds since 2001-01-01T00:00:00Z
 * (`timeIntervalSinceReferenceDate`), at millisecond precision in both directions ([roundedToMilliseconds]), so a
 * date read from a file equals the date Room gives back and is written again as the same number. Used by the library
 * backup, the activity cache, the catalog cache and the diagnostic log.
 */
object SecondsSince2001Serializer : KSerializer<Instant> {
    /** `Date.timeIntervalSinceReferenceDate` of the Unix epoch, negated: 2001-01-01 in Unix seconds. */
    const val REFERENCE_EPOCH_SECONDS: Long = 978_307_200L
    private const val MILLIS_PER_SECOND = 1_000.0
    private const val REFERENCE_EPOCH_MILLIS = REFERENCE_EPOCH_SECONDS * 1_000

    /** Beyond `Date.distantPast` and `Date.distantFuture`; a larger number in a file is not a date. */
    private const val MAXIMUM_SECONDS = 1e11

    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("SecondsSince2001", PrimitiveKind.DOUBLE)

    override fun serialize(encoder: Encoder, value: Instant) = encoder.encodeDouble(toSeconds(value))

    override fun deserialize(decoder: Decoder): Instant = fromSeconds(decoder.decodeDouble())

    fun toSeconds(value: Instant): Double =
        (value.roundedToMilliseconds().toEpochMilli() - REFERENCE_EPOCH_MILLIS) / MILLIS_PER_SECOND

    fun fromSeconds(seconds: Double): Instant {
        require(seconds.isFinite() && abs(seconds) <= MAXIMUM_SECONDS) { "Date is out of range." }
        return Instant.ofEpochMilli((seconds * MILLIS_PER_SECOND).roundToLong() + REFERENCE_EPOCH_MILLIS)
    }
}
