import Foundation

extension Date {
    /// The nearest millisecond: the one precision of every date in the files shared with Android, whose database keeps
    /// whole milliseconds. Rounding gives the same `Double` for the same millisecond whether it came from a number or
    /// from ISO 8601 text, so dates that went through a file can be compared. `Instant.roundedToMilliseconds` is the
    /// same rule on Android.
    var roundedToMilliseconds: Date {
        Date(timeIntervalSinceReferenceDate: (timeIntervalSinceReferenceDate * 1_000).rounded() / 1_000)
    }
}

extension JSONEncoder.DateEncodingStrategy {
    /// Seconds since 2001, as Swift's default, at millisecond precision.
    static let millisecondsSince2001 = custom { date, encoder in
        var container = encoder.singleValueContainer()
        try container.encode(date.roundedToMilliseconds.timeIntervalSinceReferenceDate)
    }
}

extension JSONDecoder.DateDecodingStrategy {
    static let millisecondsSince2001 = custom { decoder in
        let seconds = try decoder.singleValueContainer().decode(Double.self)
        return Date(timeIntervalSinceReferenceDate: seconds).roundedToMilliseconds
    }
}
