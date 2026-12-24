import XCTest
@testable import ForeignLanguageLearner

final class BackupDatesTests: XCTestCase {
    private struct Box: Codable, Equatable { let date: Date }

    private func roundTrip(_ date: Date) throws -> Date {
        let encoder = JSONEncoder(), decoder = JSONDecoder()
        encoder.dateEncodingStrategy = .millisecondsSince2001
        decoder.dateDecodingStrategy = .millisecondsSince2001
        return try decoder.decode(Box.self, from: encoder.encode(Box(date: date))).date
    }

    /// The same table is in `SecondsSince2001SerializerTests` on Android: both platforms round the same number to the
    /// same millisecond.
    func testRoundsToTheNearestMillisecondLikeAndroid() throws {
        let table: [(Double, Double)] = [
            (820_000_000.269_999_981, 820_000_000.27), (820_000_000.270_4, 820_000_000.27),
            (820_000_000.270_6, 820_000_000.271), (820_000_000.999_7, 820_000_001), (820_000_000, 820_000_000)
        ]
        for (seconds, expected) in table {
            XCTAssertEqual(try roundTrip(Date(timeIntervalSinceReferenceDate: seconds)).timeIntervalSinceReferenceDate, expected)
        }
        XCTAssertEqual(try roundTrip(.distantPast), .distantPast)
    }

    /// The dictionary writes its dates as ISO 8601 text and the library as numbers; the same moment must read as the
    /// same `Date` from both, because undo compares the date of a phrase with the date of its event.
    func testNumbersAndISOTextReadAsTheSameDate() throws {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        for _ in 0..<2_000 {
            let date = Date(timeIntervalSinceReferenceDate: .random(in: 0...1_500_000_000))
            let number = try roundTrip(date)
            let text = try XCTUnwrap(formatter.date(from: formatter.string(from: date.roundedToMilliseconds)))
            XCTAssertEqual(number, text.roundedToMilliseconds)
            XCTAssertEqual(try roundTrip(number), number)
            XCTAssertEqual(number.timeIntervalSince(date), 0, accuracy: 0.000_501)
        }
    }
}
