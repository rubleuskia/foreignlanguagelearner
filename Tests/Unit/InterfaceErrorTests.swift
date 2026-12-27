import AVFoundation
import StoreKit
import XCTest
@testable import ForeignLanguageLearner

/// The audio session during a phone call.
private struct RefusedAudioSession: PlaybackAudioSession {
    func activate() async throws {
        throw NSError(domain: NSOSStatusErrorDomain, code: 561_017_449, userInfo: [NSLocalizedDescriptionKey: "Session activation failed"])
    }

    func deactivate() async {}
}

/// R4-IOS1-04: the text of a system error is in the language of the phone, not of the interface.
final class InterfaceErrorTests: XCTestCase {
    func testSystemErrorsAreExplainedInTheInterfaceLanguage() {
        let network = "No network connection. Check the connection and try again."
        let space = "The file could not be saved. Check the free space on the device and try again."
        let recording = "The recording could not be played. Add its file again or download the book again."
        let expected: [(any Error, String)] = [
            (URLError(.notConnectedToInternet), network), (URLError(.networkConnectionLost), network),
            (URLError(.cannotFindHost), network), (URLError(.secureConnectionFailed), network),
            (URLError(.timedOut), "The request timed out. Try again."),
            (URLError(.cannotMoveFile), space), (CocoaError(.fileWriteOutOfSpace), space), (POSIXError(.ENOSPC), space),
            (CocoaError(.fileReadNoSuchFile), "The file could not be read. Choose it again."),
            (AVError(.fileFormatNotRecognized), recording), (URLError(.fileDoesNotExist), recording),
            (StoreKitError.networkError(URLError(.notConnectedToInternet)), network),
            (StoreKitError.unknown, "The App Store is unavailable now. Try again later."),
            (Product.PurchaseError.purchaseNotAllowed, "Purchases are not allowed on this device. Check the restrictions in Screen Time."),
            (ContextAnalysisError.busy, ContextAnalysisError.busy.userMessage),
        ]
        for language in ["ru", "pl", "en"] {
            useInterfaceLanguage(language)
            for (error, key) in expected {
                XCTAssertEqual(error.interfaceText, AppLanguage.text(key, language: language), "\(error)")
                XCTAssertEqual(error.interfaceText == key, language == "en", "\(key) has no \(language) translation")
            }
        }
    }

    func testAnUnknownSystemErrorKeepsItsCodeForSupport() {
        useInterfaceLanguage("ru")
        XCTAssertEqual(NSError(domain: "SwiftDataTest", code: 7, userInfo: [NSLocalizedDescriptionKey: "System text"]).interfaceText,
                       "Что-то пошло не так. Попробуйте ещё раз. (SwiftDataTest 7)")
        XCTAssertThrowsError(try JSONDecoder().decode([Int].self, from: Data("{".utf8))) {
            XCTAssertTrue($0.interfaceText.hasPrefix("Что-то пошло не так."), $0.interfaceText)
        }
    }

    /// R4-IOS1-04 in the readers: the alert of the player.
    @MainActor func testTheAlertOfThePlayerIsInTheInterfaceLanguage() async throws {
        useInterfaceLanguage("ru")
        let playback = PlaybackController(audioSession: RefusedAudioSession())
        defer { playback.close() }
        playback.open(url: URL(filePath: "/recording.m4a"), position: 0)
        playback.play()
        for _ in 0..<50 where playback.errorMessage == nil { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertEqual(playback.errorMessage, "Что-то пошло не так. Попробуйте ещё раз. (NSOSStatusErrorDomain 561017449)")
    }

    func testTheErrorsOfTheAppKeepTheirText() {
        useInterfaceLanguage("ru")
        XCTAssertEqual(BookDownloadError.damagedFile.interfaceText, "Файл повреждён. Скачайте книгу ещё раз.")
        XCTAssertEqual(CloudAlignmentFiles.invalid("Invalid EPUB file.").interfaceText, AppLanguage.text("Invalid EPUB file.", language: "ru"))
        // Some errors carry the key, and the screen translated it.
        XCTAssertEqual(LibraryBackupError.invalid("Cannot read the backup.").interfaceText, "Не удалось прочитать резервную копию.")
    }

    func testADamagedManifestNamesItsField() throws {
        useInterfaceLanguage("ru")
        XCTAssertThrowsError(try BookManifestValidator.decode(Data(#"{"format": "x", "schemaVersion": "one"}"#.utf8))) {
            XCTAssertEqual($0.interfaceText, "Манифест не соответствует схеме v1: schemaVersion")
        }
    }

    /// The library, the import, the catalog, the settings, the readers, the dictionary and the practice show no text of the system.
    func testScreensDoNotShowTheTextOfSystemErrors() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appending(path: "App")
        let sources = ["ContentView", "Views/LibraryBackupView", "Views/SignInViews", "Views/BookLibraryViews", "Views/ImportItemView",
            "Views/SyncReportSheet", "Views/BookImportWizard", "Views/CloudAlignmentView", "Views/CatalogView", "Views/ActivityDashboardView",
            "Views/ExportLogsButton", "Services/ActivityTimeRecorder", "Services/AccountModel", "Services/CloudAlignmentModel",
            "Services/CatalogService", "Services/PremiumModel", "Services/FeedbackModel", "Services/ReadingVocabularyStore", "Services/BookManifest",
            "Views/ReaderView", "Views/BookReaderView", "Views/YouTubeReaderView", "Views/LearningSessionView", "Views/DictionaryView",
            "Views/DictionaryEntryPage", "Views/ReadingVocabularyViews", "Services/PlaybackController", "Services/BookPlaybackController",
            "Services/YouTubePlayback"]
        for source in sources {
            let text = try String(contentsOf: app.appending(path: "\(source).swift"), encoding: .utf8)
            XCTAssertNil(text.range(of: #"\b(error|failure)\.localizedDescription"#, options: .regularExpression), source)
        }
    }
}
