package com.rubleuskia.foreignlanguagelearner.core.json

import java.time.Instant
import java.time.temporal.ChronoUnit

private const val HALF_A_MILLISECOND_NANOS = 500_000L

/**
 * The nearest millisecond: the one precision of every date in the files shared with iOS and in the Room columns
 * (`Converters`). A file carries a date as a `Double` of seconds, which falls a hair below or above the millisecond it
 * stands for (16.270 reads as 16.269999981), so a date is always rounded and never truncated. `Date.roundedToMilliseconds`
 * is the same rule on iOS.
 */
fun Instant.roundedToMilliseconds(): Instant = plusNanos(HALF_A_MILLISECOND_NANOS).truncatedTo(ChronoUnit.MILLIS)
