package com.rubleuskia.foreignlanguagelearner.core.json

import java.time.Instant

/** The Foundation `Date` sentinels, so they survive every date encoding the app writes. */
object SwiftDate {
    /** `Date.distantPast`: 0001-01-01T00:00:00Z. */
    val DISTANT_PAST: Instant = Instant.parse("0001-01-01T00:00:00Z")

    /** `Date.distantFuture`: 4001-01-01T00:00:00Z. */
    val DISTANT_FUTURE: Instant = Instant.parse("4001-01-01T00:00:00Z")
}
