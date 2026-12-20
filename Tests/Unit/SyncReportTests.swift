import XCTest
@testable import ForeignLanguageLearner

@MainActor
final class SyncReportTests: XCTestCase {
    func testCaptureTakesTheActiveCueWithNeighboursAndEncodesTheServerContract() throws {
        let item = LearningItem(id: UUID(), title: "Lalka", mediaKind: "audio", mediaFilename: "", transcriptFilename: "", duration: 100, segments: [])
        let track = LearningTrack(id: "t1", title: "Rozdział 1", mediaFilename: "a.m4a", subtitleFilename: "a.vtt", duration: 100,
                                  alignmentStatus: .reviewRequired, wordTimingsFilename: "w.json")
        item.tracks = [track]
        let segments: [TranscriptSegment] = (0..<10).map { (index: Int) -> TranscriptSegment in
            let start = Double(index * 10)
            return TranscriptSegment(start: start, end: start + 9, text: "Fraza \(index)")
        }
        let words: [TranscriptWordTiming] = (0..<60).map { (index: Int) -> TranscriptWordTiming in
            TranscriptWordTiming(range: NSRange(location: 0, length: 5), start: Double(index), end: Double(index) + 0.5, isSpoken: true)
        }
        let document = TranscriptDocument(segments: segments, wordTimings: words)
        let client = SyncReport.Client(appVersion: "1.0 (1)", os: "iOS 26", device: "iPhone", locale: "ru_RU")
        let report = SyncReport.capture(item: item, track: track, document: document, position: 52, rate: 1.25, playing: true,
                                        mode: "track", client: client, now: Date(timeIntervalSince1970: 0))
        XCTAssertEqual(report.segments.map(\.index), [2, 3, 4, 5, 6, 7, 8])
        XCTAssertEqual(report.segments.filter(\.active).map(\.index), [5])
        XCTAssertEqual(report.words.count, 40)
        XCTAssertEqual(report.track.alignmentStatus, "review-required")
        XCTAssertNotNil(UUID(uuidString: report.reportId))
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: report.encoded()) as? [String: Any])
        XCTAssertEqual(Set(json.keys), ["schema_version", "report_id", "kind", "reported_at", "book", "track", "playback", "segments", "words", "client"])
        XCTAssertEqual((json["playback"] as? [String: Any])?["rate"] as? Double, 1.25)
        XCTAssertEqual((json["track"] as? [String: Any])?["has_word_timings"] as? Bool, true)
        XCTAssertEqual((json["book"] as? [String: Any])?["track_count"] as? Int, 1)
    }

    func testCaptureInAGapKeepsTheLastStartedCueWithoutMarkingItActive() {
        let item = LearningItem(id: UUID(), title: "Book", mediaKind: "audio", mediaFilename: "", transcriptFilename: "", duration: 30, segments: [])
        let track = LearningTrack(id: "t", title: "T", mediaFilename: "a.m4a", duration: 30, alignmentStatus: .aligned)
        item.tracks = [track]
        let document = TranscriptDocument(segments: [.init(start: 0, end: 5, text: "A"), .init(start: 20, end: 25, text: "B")])
        let report = SyncReport.capture(item: item, track: track, document: document, position: 10, rate: 1, playing: false, mode: "track",
                                        client: .init(appVersion: "1", os: "iOS", device: "x", locale: "en"))
        XCTAssertEqual(report.segments.map(\.index), [0, 1])
        XCTAssertTrue(report.segments.allSatisfy { !$0.active })
        XCTAssertTrue(report.words.isEmpty)
    }
}
