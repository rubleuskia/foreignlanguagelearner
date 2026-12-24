import SwiftUI
import XCTest
@testable import ForeignLanguageLearner

/// One rule for every reader: it opens at the place the person left away from the audio, otherwise at the audio.
final class ReadingPlaceTests: XCTestCase {
    private func document() -> TranscriptDocument {
        TranscriptDocument(segments: (0..<200).map {
            .init(start: 40 + Double($0) * 10, end: 45 + Double($0) * 10, text: "Phrase \($0) of a chapter with pauses between its phrases.")
        })
    }

    func testAudioHasAPlaceBetweenPhrasesAndBeforeTheFirst() {
        let document = document()
        XCTAssertNil(document.activeSegment(at: 0))
        XCTAssertEqual(document.audioSegment(at: 0), 0, "Before the narrator starts")
        XCTAssertEqual(document.audioSegment(at: 52), 1, "Spoken now")
        XCTAssertNil(document.activeSegment(at: 57))
        XCTAssertEqual(document.audioSegment(at: 57), 1, "A pause belongs to the phrase just spoken")
        XCTAssertEqual(document.audioSegment(at: 9_999), 199)
        XCTAssertNil(TranscriptDocument(segments: [.init(start: nil, end: nil, text: "Untimed")]).audioSegment(at: 1))
        XCTAssertNil(TranscriptDocument(segments: []).audioSegment(at: 1))
    }

    func testTheVeryBeginningIsAPlaceAndZeroIsNone() {
        let item = LearningItem(id: UUID(), title: "Book", mediaKind: "audio", mediaFilename: "", transcriptFilename: "",
                                duration: 1, segments: [])
        XCTAssertNil(item.readingPlace)
        item.readingPlace = 0
        XCTAssertEqual(item.readingPlace, 1)
        item.readingPlace = 42
        XCTAssertEqual(item.readingCharacterOffset, 42)
        item.readingPlace = nil
        XCTAssertEqual(item.readingCharacterOffset, 0)
    }

    /// Vertical layout: following decides, the place left is not overridden by the audio.
    @MainActor func testScrollingTextOpensAtThePlaceLeftOrAtTheAudio() throws {
        let document = document()
        func offset(place: Int?, following: Bool, audio: Int) -> CGFloat {
            let parent = TranscriptTextView(document: document, activeSegment: nil, audioSegment: audio,
                following: .constant(following), followGeneration: 0, onSelectionBegan: {}, readingPlace: place)
            let coordinator = parent.makeCoordinator()
            let view = TranscriptTextView.makeTextView(frame: CGRect(x: 0, y: 0, width: 390, height: 600))
            coordinator.apply(to: view)
            view.layoutIfNeeded()
            UIView.performWithoutAnimation {
                coordinator.restoreReadingPosition(in: view)
                coordinator.applyFollow(to: view)
            }
            view.layer.removeAllAnimations()
            return view.contentOffset.y
        }
        let left = document.ranges[100].location
        XCTAssertGreaterThan(offset(place: left, following: false, audio: 0), 1_000, "The place left, not the audio at the top")
        XCTAssertEqual(offset(place: nil, following: true, audio: 0), 0, accuracy: 30)
        XCTAssertGreaterThan(offset(place: nil, following: false, audio: 150), 1_000,
                             "Without a place, e.g. after a word was selected, the text opens at the audio")
    }

    /// R2-IOS2-06: the choice is in the book at once, not when the reader has finished closing.
    @MainActor func testChosenChapterIsStoredWithoutClosingTheReader() {
        var first = LearningTrack(id: "one", title: "One", mediaFilename: "one.wav", duration: 100, alignmentStatus: .aligned)
        var second = LearningTrack(id: "two", title: "Two", mediaFilename: "two.wav", duration: 100, alignmentStatus: .aligned)
        first.lastPosition = 30; first.readingCharacterOffset = 700
        second.lastPosition = 60; second.readingCharacterOffset = 900
        let item = LearningItem(id: UUID(), title: "Book", mediaKind: "audio", mediaFilename: "", transcriptFilename: "",
                                duration: 200, segments: [], tracks: [first, second], lastTrackID: "one")
        let playback = BookPlaybackController()
        playback.open(item: item)
        defer { playback.close() }
        playback.chooseTrack("two", in: item)
        XCTAssertEqual(item.lastTrackID, "two")
        XCTAssertEqual(item.lastPosition, 100, accuracy: 0.01)
        XCTAssertEqual(item.tracks[1].lastPosition, 0)
        XCTAssertNil(item.tracks[1].readingCharacterOffset, "R2-IOS2-01: the chosen chapter starts at its beginning")
        XCTAssertEqual(item.tracks[0].lastPosition, 30, accuracy: 0.01, "The chapter left keeps its audio position")
        XCTAssertEqual(item.tracks[0].readingCharacterOffset, 700, "and its place")
    }
}
