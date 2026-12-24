import XCTest
import SwiftData
@testable import ForeignLanguageLearner

final class YouTubeImportTests: XCTestCase {
    func testOnlyYouTubeVideoURLsAreAccepted() {
        for url in ["https://youtu.be/jNQXAC9IVRw?t=2", "https://m.youtube.com/watch?v=jNQXAC9IVRw", "https://www.youtube.com/shorts/jNQXAC9IVRw"] {
            XCTAssertEqual(YouTubeImport.videoID(from: url), "jNQXAC9IVRw")
        }
        for url in ["https://youtube.com.evil.test/watch?v=jNQXAC9IVRw", "http://youtube.com/watch?v=jNQXAC9IVRw", "https://youtube.com/playlist?list=test", "https://youtube.com/watch?v=bad'ID"] {
            XCTAssertNil(YouTubeImport.videoID(from: url))
        }
    }

    /// The Safari share screen was English in every interface language.
    func testShareExtensionTextsAreTranslated() throws {
        let url = try XCTUnwrap(Bundle.main.url(forResource: "YouTubeCapture", withExtension: "js"))
        let script = try String(contentsOf: url, encoding: .utf8)
        let captureErrors = script.matches(of: /fail\('([^']+)'\)/).map { String($0.output.1) }
        XCTAssertGreaterThan(captureErrors.count, 5)
        let keys = YouTubeShareMessage.allCases.map(\.rawValue) + captureErrors
            + [YouTubeImport.Failure.invalid, .unavailable].map(\.localizedDescription)
        for language in ["ru", "pl"] {
            XCTAssertEqual(keys.filter { AppLanguage.text($0, language: language) == $0 }, [], language)
        }
        let video = YouTubeImport(videoID: "jNQXAC9IVRw", title: "Zoo", language: "pl", duration: 9,
            cues: (0..<3).map { .init(start: Double($0), end: Double($0) + 1, text: "Kot") })
        XCTAssertEqual(YouTubeShareMessage.summary(of: video, in: "ru"),
                       "Zoo\n\nPL · 3 фрагмента субтитров\n\nСохранить это видео в Language Learner?")
    }

    /// The extension is another process: it sees only the copy of the language that the app leaves in the shared storage.
    @MainActor func testShareExtensionReceivesTheChosenLanguage() async {
        useInterfaceLanguage("ru")
        _ = AppLanguage.current
        for language in ["pl", "en"] {
            UserDefaults.standard.set(language, forKey: AppLanguage.key)
            let copied = expectation(for: NSPredicate { _, _ in AppLanguage.sharedWithExtension == language }, evaluatedWith: nil)
            await fulfillment(of: [copied], timeout: 2)
        }
    }

    func testRejectsBrokenTimingAndPreservesCueGaps() throws {
        var value = YouTubeImport(videoID: "jNQXAC9IVRw", title: "Sample", language: "en", duration: 19,
            cues: [.init(start: 1.2, end: 3.36, text: "First"), .init(start: 5.318, end: 7.974, text: "Second")])
        let valid = try value.validated()
        let document = TranscriptDocument(segments: valid.cues.map { .init(start: $0.start, end: $0.end, text: $0.text) })
        XCTAssertEqual(document.activeSegment(at: 2), 0)
        XCTAssertNil(document.activeSegment(at: 4))
        XCTAssertEqual(document.activeSegment(at: 6), 1)
        value.cues[1].end = 40
        XCTAssertThrowsError(try value.validated())
        value.cues[1].end = 7.974
        value.cues[1].start = -1
        XCTAssertThrowsError(try value.validated())
        value.cues[1].start = 5
        value.duration = .nan
        XCTAssertThrowsError(try value.validated())
    }

    func testThumbnailFallbackProducesLocalJPEGAndRemovesDownloads() async throws {
        let downloads = ThumbnailDownloads(firstStatus: 404)
        let data = await YouTubeCoverService.fetch(videoID: "lmaZWix9h6M") { try await downloads.download($0) }
        let cover = try XCTUnwrap(data)
        XCTAssertEqual(Array(cover.prefix(2)), [0xff, 0xd8])
        let urls = await downloads.requests
        XCTAssertEqual(urls.map(\.absoluteString), [
            "https://i.ytimg.com/vi/lmaZWix9h6M/maxresdefault.jpg",
            "https://i.ytimg.com/vi/lmaZWix9h6M/hqdefault.jpg"
        ])
        let files = await downloads.temporaryFiles
        XCTAssertEqual(files.count, 2)
        XCTAssertTrue(files.allSatisfy { !FileManager.default.fileExists(atPath: $0.path) })
    }

    func testUnavailableAndInvalidThumbnailsAreOptional() async throws {
        let downloads = ThumbnailDownloads(firstStatus: 200, validImage: false)
        let cover = await YouTubeCoverService.fetch(videoID: "lmaZWix9h6M") { try await downloads.download($0) }
        XCTAssertNil(cover)
        let urls = await downloads.requests
        XCTAssertEqual(urls.count, 2)
        let files = await downloads.temporaryFiles
        XCTAssertTrue(files.allSatisfy { !FileManager.default.fileExists(atPath: $0.path) })
        let offline = await YouTubeCoverService.fetch(videoID: "lmaZWix9h6M") { _ in
            throw URLError(.notConnectedToInternet)
        }
        XCTAssertNil(offline)
    }

    @MainActor func testSubtitleReplacementKeepsIdentityPositionCoverAndDictionaryLanguage() throws {
        let container = try ModelContainer(for: LearningItem.self, DictionaryEntry.self,
                                          configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        let context = container.mainContext
        let item = LearningItem(id: UUID(), title: "Video", mediaKind: "youtube", mediaFilename: "",
                                transcriptFilename: "", duration: 100,
                                segments: [.init(start: 0, end: 10, text: "English")], sourceLanguageCode: "en")
        item.youtubeVideoID = "lmaZWix9h6M"
        item.lastPosition = 45
        item.coverFilename = "cover.jpg"
        item.readingCharacterOffset = 20
        item.isBookCompleted = true
        context.insert(item)
        let entry = DictionaryEntry(text: "English", item: item, segmentIndex: 0)
        context.insert(entry)
        try context.save()
        XCTAssertTrue(item.isYouTube)
        XCTAssertEqual(item.youtubeURL?.absoluteString, "https://www.youtube.com/watch?v=lmaZWix9h6M")
        let value = YouTubeImport(videoID: "lmaZWix9h6M", title: "Video", language: "pl", duration: 100,
                                  cues: [.init(start: 0, end: 10, text: "Polski")])
        try YouTubeTranscriptUpdateService.replace(value, language: "pl", item: item, context: context)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningItem>()), 1)
        XCTAssertEqual(item.segments.first?.text, "Polski")
        XCTAssertEqual(item.sourceLanguageCode, "pl")
        XCTAssertEqual(item.lastPosition, 45)
        XCTAssertEqual(item.coverFilename, "cover.jpg")
        XCTAssertEqual(item.readingCharacterOffset, 0)
        XCTAssertFalse(item.isBookCompleted)
        XCTAssertFalse(item.resourceRevision.isEmpty)
        XCTAssertNil(entry.segmentIndex)
        XCTAssertEqual(entry.sourceLanguageCode, "en")
        var otherVideo = value
        otherVideo.videoID = "jNQXAC9IVRw"
        XCTAssertThrowsError(try YouTubeTranscriptUpdateService.replace(otherVideo, language: "pl", item: item, context: context))
        let revision = item.resourceRevision
        var replacement = value
        replacement.language = "en"
        replacement.cues[0].text = "Changed"
        replacement.language = "en"
        XCTAssertThrowsError(try YouTubeTranscriptUpdateService.replace(replacement, language: "en", item: item,
            context: context, save: { throw CocoaError(.fileWriteUnknown) }))
        XCTAssertEqual(item.segments.first?.text, "Polski")
        XCTAssertEqual(item.sourceLanguageCode, "pl")
        XCTAssertEqual(item.resourceRevision, revision)
        XCTAssertEqual(item.lastPosition, 45)
        XCTAssertThrowsError(try YouTubeTranscriptUpdateService.replace(value, language: "pl", item: item,
            expectedRevision: "stale", context: context))
        XCTAssertThrowsError(try YouTubeTranscriptUpdateService.replace(value, language: "en", item: item, context: context))
    }

    @MainActor func testPlaybackKeepsSavedPositionUntilPlayerReportsProgress() {
        let playback = YouTubePlayback(initialPosition: 123.5)
        XCTAssertEqual(playback.position, 123.5)
        XCTAssertFalse(playback.hasReceivedPosition)
        XCTAssertEqual(YouTubePlayback(initialPosition: .nan).position, 0)
    }
}

private actor ThumbnailDownloads {
    let firstStatus: Int
    let validImage: Bool
    var requests: [URL] = []
    var temporaryFiles: [URL] = []

    init(firstStatus: Int, validImage: Bool = true) {
        self.firstStatus = firstStatus
        self.validImage = validImage
    }

    func download(_ request: URLRequest) throws -> (URL, URLResponse) {
        let url = try XCTUnwrap(request.url)
        requests.append(url)
        let temporaryURL = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        temporaryFiles.append(temporaryURL)
        let image = Data(base64Encoded: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")!
        try (validImage ? image : Data("invalid image".utf8)).write(to: temporaryURL)
        let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: requests.count == 1 ? firstStatus : 200,
                                                   httpVersion: nil, headerFields: nil))
        return (temporaryURL, response)
    }
}

import JavaScriptCore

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
