import XCTest
@testable import ForeignLanguageLearner

final class YouTubeVideoTests: XCTestCase {
    func testOnlyYouTubeVideoURLsAreAccepted() {
        for url in ["https://youtu.be/jNQXAC9IVRw?t=2", "https://m.youtube.com/watch?v=jNQXAC9IVRw", "https://www.youtube.com/shorts/jNQXAC9IVRw"] {
            XCTAssertEqual(YouTubeLink.videoID(from: url), "jNQXAC9IVRw")
        }
        for url in ["https://youtube.com.evil.test/watch?v=jNQXAC9IVRw", "http://youtube.com/watch?v=jNQXAC9IVRw", "https://youtube.com/playlist?list=test", "https://youtube.com/watch?v=bad'ID"] {
            XCTAssertNil(YouTubeLink.videoID(from: url))
        }
    }

    @MainActor func testASavedVideoKeepsItsIdentityAndSourceLink() {
        let item = LearningItem(id: UUID(), title: "Video", mediaKind: "youtube", mediaFilename: "",
                                transcriptFilename: "", duration: 100,
                                segments: [.init(start: 0, end: 10, text: "English")], sourceLanguageCode: "en")
        XCTAssertFalse(item.isYouTube)
        item.youtubeVideoID = "lmaZWix9h6M"
        XCTAssertTrue(item.isYouTube)
        XCTAssertEqual(item.youtubeURL?.absoluteString, "https://www.youtube.com/watch?v=lmaZWix9h6M")
    }

    @MainActor func testPlaybackKeepsSavedPositionUntilPlayerReportsProgress() {
        let playback = YouTubePlayback(initialPosition: 123.5)
        XCTAssertEqual(playback.position, 123.5)
        XCTAssertFalse(playback.hasReceivedPosition)
        XCTAssertEqual(YouTubePlayback(initialPosition: .nan).position, 0)
    }
}

import JavaScriptCore
import SwiftData
import SwiftUI
import WebKit

final class YouTubeRotationTests: XCTestCase {
    /// R3-AND2-02: a new player would start from the place saved when the video was opened, and would play after a pause.
    @MainActor func testRotationKeepsThePlayer() throws {
        let container = try ModelContainer(for: LearningItem.self, DictionaryEntry.self, ReadVocabularyWord.self,
                                           ReadVocabularyBatch.self, UserActivityEvent.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        let item = LearningItem(id: UUID(), title: "Video", mediaKind: "youtube", mediaFilename: "", transcriptFilename: "",
                                duration: 100, segments: [.init(start: 0, end: 10, text: "English")], sourceLanguageCode: "en")
        container.mainContext.insert(item)
        let host = UIHostingController(rootView: NavigationStack { YouTubeReaderView(item: item, videoID: "jNQXAC9IVRw") }
            .modelContainer(container).environment(ReadingVocabularyStore()))
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 402, height: 874))
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true; window.rootViewController = nil }
        func player(_ view: UIView) -> WKWebView? {
            (view as? WKWebView) ?? view.subviews.lazy.compactMap { player($0) }.first
        }
        func settle() { window.layoutIfNeeded(); RunLoop.main.run(until: .now + 0.5) }
        settle()
        let upright = try XCTUnwrap(player(window))
        host.traitOverrides.verticalSizeClass = .compact
        window.frame = CGRect(x: 0, y: 0, width: 874, height: 402)
        settle()
        XCTAssertLessThan(upright.bounds.width, 500, "The video now stands beside the text")
        XCTAssertIdentical(player(window), upright)
        host.traitOverrides.verticalSizeClass = .regular
        window.frame = CGRect(x: 0, y: 0, width: 402, height: 874)
        settle()
        XCTAssertIdentical(player(window), upright)
    }
}

final class YouTubePlayerCodecTests: XCTestCase {
    /// IOS2-05: the player's page refuses AV1, VP9 and Opus so YouTube serves H.264 with AAC.
    func testPlayerPageRefusesCodecsTheSimulatorCannotDecode() throws {
        let context = try XCTUnwrap(JSContext())
        context.evaluateScript("""
            var window = this;
            window.MediaSource = { isTypeSupported: function (type) { return true; } };
            window.ManagedMediaSource = { isTypeSupported: function (type) { return true; } };
            function HTMLMediaElement() {}
            HTMLMediaElement.prototype.canPlayType = function (type) { return 'probably'; };
            window.HTMLMediaElement = HTMLMediaElement;
            """)
        context.evaluateScript(YouTubePlayerView.codecPreferenceScript)
        XCTAssertNil(context.exception)
        func supported(_ type: String) -> Bool {
            context.evaluateScript("MediaSource.isTypeSupported('\(type)')").toBool()
        }
        XCTAssertFalse(supported("video/mp4; codecs=\"av01.0.00M.08\""))
        XCTAssertFalse(supported("video/webm; codecs=\"vp09.00.10.08\""))
        XCTAssertFalse(context.evaluateScript("ManagedMediaSource.isTypeSupported('audio/webm; codecs=\"opus\"')").toBool())
        XCTAssertTrue(supported("video/mp4; codecs=\"avc1.42E01E\""))
        XCTAssertTrue(supported("audio/mp4; codecs=\"mp4a.40.2\""))
        XCTAssertEqual(context.evaluateScript("new HTMLMediaElement().canPlayType('video/webm; codecs=\"vp9\"')").toString(), "")
        XCTAssertEqual(context.evaluateScript("new HTMLMediaElement().canPlayType('video/mp4; codecs=\"avc1.42E01E, mp4a.40.2\"')").toString(), "probably")
    }
}
