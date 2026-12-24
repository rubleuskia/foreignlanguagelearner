import os
import XCTest
import ZIPFoundation
@testable import ForeignLanguageLearner

final class InterfaceLanguageTests: XCTestCase {
    func testResolvedKeepsSupportedLanguagesAndFallsBackToTheDevice() {
        XCTAssertEqual(AppLanguage.resolved("ru"), "ru")
        XCTAssertEqual(AppLanguage.resolved("en"), "en")
        XCTAssertEqual(AppLanguage.resolved("pl"), "pl")
        XCTAssertEqual(AppLanguage.resolved("de", deviceDefault: "pl"), "pl")
        XCTAssertEqual(AppLanguage.resolved(nil, deviceDefault: "en"), "en")
    }

    func testFirstLanguageComesFromTheDeviceWhenTheAppSupportsIt() {
        XCTAssertEqual(AppLanguage.preferred(["en-US"]), "en")
        XCTAssertEqual(AppLanguage.preferred(["pl-PL", "en-GB"]), "pl")
        XCTAssertEqual(AppLanguage.preferred(["de-DE", "en-DE"]), "en")
        XCTAssertEqual(AppLanguage.preferred(["ru-KZ"]), "ru")
        XCTAssertEqual(AppLanguage.preferred(["de-DE"]), "ru")
        XCTAssertEqual(AppLanguage.preferred([]), "ru")
    }

    func testEffectiveLanguageFollowsTheStoredPreferenceOutsideUITests() {
        XCTAssertEqual(AppLanguage.effective("pl"), "pl")
        XCTAssertEqual(AppLanguage.effective(nil), AppLanguage.deviceDefault)
        XCTAssertEqual(AppLanguage.text("Settings", language: "pl"), "Ustawienia")
        XCTAssertEqual(AppLanguage.text("Settings", language: "ru"), "Настройки")
        XCTAssertEqual(AppLanguage.text("Settings", language: "en"), "Settings")
    }

    /// A string is translated only when its key is in the table. These were shown in English on Russian and Polish
    /// screens (dictionary import modes and preview, the import wizard, cloud alignment).
    func testImportAndBackupScreensAreTranslated() throws {
        let russian = try strings("ru")
        let keys = DictionaryImportMode.allCases.map(\.rawValue)
            + ["Unchanged", "Skipped", "Add later", "Book title", "Downloading book…"]
        XCTAssertEqual(keys.filter { russian[$0] == nil }, [])
    }

    /// Every string translated into Russian must also be in Polish, with the same format arguments.
    func testPolishCoversEveryRussianStringWithMatchingFormatArguments() throws {
        let russian = try strings("ru")
        let polish = try strings("pl")
        let missing = russian.keys.filter { polish[$0] == nil }.sorted()
        XCTAssertEqual(missing, [], "Missing Polish strings")
        for (key, value) in polish {
            XCTAssertEqual(specifiers(value), specifiers(key), "Format arguments differ for \(key)")
        }
    }

    /// IOS2-03: a key that is missing from the tables is shown in English ("1 of 4"). Reads the sources next to this test.
    func testEveryLiteralKeyInTheSourcesIsTranslated() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appending(path: "App")
        let files = try XCTUnwrap(FileManager.default.enumerator(at: app, includingPropertiesForKeys: nil))
            .compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" }
        XCTAssertGreaterThan(files.count, 50)
        let call = try NSRegularExpression(pattern: #"AppLanguage\.(?:text|format)\("([^"\\]*)""#)
        var keys: Set<String> = []
        for file in files {
            let source = try String(contentsOf: file, encoding: .utf8)
            for match in call.matches(in: source, range: NSRange(source.startIndex..., in: source)) {
                keys.insert((source as NSString).substring(with: match.range(at: 1)))
            }
        }
        XCTAssertGreaterThan(keys.count, 100)
        for language in ["ru", "pl"] {
            let table = try strings(language)
            let plurals = try XCTUnwrap(Bundle.main.url(forResource: "Localizable", withExtension: "stringsdict",
                                                        subdirectory: nil, localization: language))
            let pluralKeys = Set(try XCTUnwrap(NSDictionary(contentsOf: plurals)).allKeys.compactMap { $0 as? String })
            XCTAssertEqual(keys.filter { table[$0] == nil && !pluralKeys.contains($0) }.sorted(), [], language)
        }
    }

    /// A message kept in a variable is translated when it is shown, so it must be a whole key: a value inside it cannot be
    /// looked up. "Could not open Chapter one." and the notes about an unfinished round were shown in English.
    func testEveryMessageKeptForLaterIsTranslated() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appending(path: "App")
        let files = try XCTUnwrap(FileManager.default.enumerator(at: app, includingPropertiesForKeys: nil))
            .compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" && !$0.lastPathComponent.hasPrefix("Exam") }
        let kept = try NSRegularExpression(pattern: #"(?:(?:\b[mM]essage|[a-z]Message|\berror|[a-z]Error) = |defaults\.set\()"([A-Z](?:[^"\\]|\\.)*)""#)
        var messages: Set<String> = []
        for file in files {
            let source = try String(contentsOf: file, encoding: .utf8)
            for match in kept.matches(in: source, range: NSRange(source.startIndex..., in: source)) {
                messages.insert((source as NSString).substring(with: match.range(at: 1)))
            }
        }
        XCTAssertGreaterThan(messages.count, 8)
        for language in ["ru", "pl"] {
            let table = try strings(language)
            XCTAssertEqual(messages.filter { table[$0] == nil }.sorted(), [], language)
        }
    }

    /// R3-PAR-09a: `Stepper("Part length: \(minutes) minutes")` asks the table for "Part length: %lld minutes". A value goes
    /// into a text through `AppLanguage.format`, whose keys the test above checks.
    func testNoControlHasALiteralTitleWithAValueInside() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appending(path: "App")
        let files = try XCTUnwrap(FileManager.default.enumerator(at: app, includingPropertiesForKeys: nil))
            .compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" && !$0.path.contains("Exam") }
        let titled = try NSRegularExpression(pattern: #"\b(?:Text|Button|Label|Toggle|Stepper|Section|Picker|Menu|Link|LabeledContent|ProgressView|navigationTitle|accessibilityLabel|accessibilityHint)\("((?:[^"\\]|\\.)*)""#)
        let literal = try NSRegularExpression(pattern: #"\\\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)"#)
        var found: [String] = []
        for file in files {
            let source = try String(contentsOf: file, encoding: .utf8)
            for match in titled.matches(in: source, range: NSRange(source.startIndex..., in: source)) {
                let title = (source as NSString).substring(with: match.range(at: 1))
                let words = literal.stringByReplacingMatches(in: title, range: NSRange(title.startIndex..., in: title), withTemplate: "")
                if title != words, words.range(of: "[A-Za-z]{2}", options: .regularExpression) != nil { found.append("\(file.lastPathComponent): \(title)") }
            }
        }
        XCTAssertEqual(found.sorted(), [])
    }

    /// The activity calendar was described as "Green marks days…", but its mark has the accent colour, which is brown in
    /// the light theme. Text that names a colour goes wrong with the next palette, so none does.
    func testTextDoesNotNameTheColourOfAMark() throws {
        for language in ["ru", "pl"] {
            let named = try strings(language).filter {
                "\($0.key) \($0.value)".range(of: #"\bgreen\b|зел[её]н|zielon"#, options: [.regularExpression, .caseInsensitive]) != nil
            }
            XCTAssertEqual(named.keys.sorted(), [], language)
        }
    }

    private func strings(_ language: String) throws -> [String: String] {
        let url = try XCTUnwrap(Bundle.main.url(forResource: "Localizable", withExtension: "strings",
                                                subdirectory: nil, localization: language))
        return try XCTUnwrap(NSDictionary(contentsOf: url) as? [String: String])
    }

    private func specifiers(_ text: String) -> [String] {
        let regex = try! NSRegularExpression(pattern: "%(?:\\d+\\$)?(?:lld|ld|d|@|f|\\.\\d+f|%)")
        let range = NSRange(text.startIndex..., in: text)
        return regex.matches(in: text, range: range).compactMap { Range($0.range, in: text).map { String(text[$0]) } }.sorted()
    }

    /// R2-PAR-10: "1 уникальных слов" came from a single format for every number.
    func testWordCountsUseThePluralForm() {
        let stored = UserDefaults.standard.string(forKey: AppLanguage.key)
        defer { UserDefaults.standard.set(stored, forKey: AppLanguage.key) }
        let expected: [String: [String: [Int: String]]] = [
            "en": ["%d unique words": [1: "1 unique word", 2: "2 unique words"]],
            "ru": ["%d unique words": [1: "1 уникальное слово", 3: "3 уникальных слова", 5: "5 уникальных слов"]],
            "pl": ["%d unique words": [1: "1 unikalne słowo", 3: "3 unikalne słowa", 5: "5 unikalnych słów"]],
        ]
        for (language, formats) in expected {
            UserDefaults.standard.set(language, forKey: AppLanguage.key)
            for (key, counts) in formats {
                for (count, text) in counts { XCTAssertEqual(AppLanguage.format(key, count), text) }
            }
        }
    }

    /// IOS1-03: "1 chapters" and "1 глав" came from a single format for every number.
    func testCountsUseThePluralFormOfTheInterfaceLanguage() {
        let stored = UserDefaults.standard.string(forKey: AppLanguage.key)
        defer { UserDefaults.standard.set(stored, forKey: AppLanguage.key) }
        let expected: [String: [Int: String]] = [
            "en": [1: "1 chapter", 2: "2 chapters"],
            "ru": [1: "1 глава", 3: "3 главы", 5: "5 глав", 21: "21 глава"],
            "pl": [1: "1 rozdział", 3: "3 rozdziały", 5: "5 rozdziałów"],
        ]
        for (language, counts) in expected {
            UserDefaults.standard.set(language, forKey: AppLanguage.key)
            for (count, text) in counts {
                XCTAssertEqual(AppLanguage.format("%d chapters", count), text)
            }
        }
    }
}

/// R2-IOS1-02: SwiftUI redraws a view when something its body read reports a change. Interface text read the chosen
/// language straight from UserDefaults, which reports nothing, so nested rows kept the previous language.
@MainActor final class InterfaceLanguageObservationTests: XCTestCase {
    func testReadingInterfaceTextObservesTheChosenLanguage() async {
        let stored = UserDefaults.standard.string(forKey: AppLanguage.key)
        defer { UserDefaults.standard.set(stored, forKey: AppLanguage.key) }
        UserDefaults.standard.set("ru", forKey: AppLanguage.key)
        let reads: [(String, @MainActor () -> Void)] = [
            ("text", { _ = AppLanguage.text("All") }),
            ("format", { _ = AppLanguage.format("%d chapters", 2) }),
            ("language name", { _ = SourceLanguage.name(for: "pl") }),
        ]
        for (name, read) in reads {
            UserDefaults.standard.set("ru", forKey: AppLanguage.key)
            let changed = expectation(description: "\(name) follows the language")
            withObservationTracking(read) { changed.fulfill() }
            UserDefaults.standard.set("pl", forKey: AppLanguage.key)
            await fulfillment(of: [changed], timeout: 2)
        }
    }

    func testAnUnrelatedPreferenceDoesNotRedrawInterfaceText() {
        // The tracking outlives this test, so it counts instead of failing: a later test does change the language.
        let redraws = OSAllocatedUnfairLock(initialState: 0)
        withObservationTracking { _ = AppLanguage.text("All") } onChange: { redraws.withLock { $0 += 1 } }
        UserDefaults.standard.set(UUID().uuidString, forKey: "interface-language-test.unrelated")
        UserDefaults.standard.removeObject(forKey: "interface-language-test.unrelated")
        RunLoop.main.run(until: Date().addingTimeInterval(0.1))
        XCTAssertEqual(redraws.withLock { $0 }, 0)
    }
}

/// R2-IOS1-04, R2-PAR-11: the import errors a reader sees exist in every interface language.
final class ImportErrorLanguageTests: XCTestCase {
    private static let sources = ["Services/TranscriptParser", "Services/VocabularyImportPreview", "Services/MediaImportService",
        "Services/BookImportService", "Services/BookManifest", "Services/BookResourceUpdateService", "Services/BookCoverService",
        "Services/WordAudioTiming", "Services/WordTimingUpdateService", "Services/CloudAlignmentFiles",
        "Views/ImportItemView", "Views/BookImportWizard"]

    /// Reads the messages from the source, so a new one without a translation fails here.
    func testEveryImportErrorIsTranslated() throws {
        let app = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appending(path: "App")
        let thrown = try NSRegularExpression(pattern: #"invalid\((?:AppLanguage\.format\()?(?:\w+ \? "((?:[^"\\]|\\.)*)" : )?"((?:[^"\\]|\\.)*)""#)
        var messages = Set<String>()
        for source in Self.sources {
            let text = try String(contentsOf: app.appending(path: "\(source).swift"), encoding: .utf8)
            for match in thrown.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
                for group in 1...2 { if let range = Range(match.range(at: group), in: text) { messages.insert(String(text[range])) } }
            }
        }
        XCTAssertGreaterThan(messages.count, 70)
        XCTAssertEqual(messages.filter { $0.contains("\\(") }.sorted(), [], "A value inside the key cannot be looked up: use AppLanguage.format")
        for language in ["ru", "pl"] {
            let missing = messages.filter { AppLanguage.text($0, language: language) == $0 }.sorted()
            XCTAssertEqual(missing, [], "No \(language) translation")
        }
    }

    /// R3-IOS1-03: "The operation couldn’t be completed. (ZIPFoundation.Archive.ArchiveError error 13.)"
    func testAFileThatIsNotAnArchiveIsExplainedInTheInterfaceLanguage() async throws {
        useInterfaceLanguage("ru")
        let url = FileManager.default.temporaryDirectory.appending(path: "\(UUID()).zip")
        defer { try? FileManager.default.removeItem(at: url) }
        try Data("This is not an archive".utf8).write(to: url)
        var messages: [String] = []
        do { _ = try await BookImportService().previewArchive(url) } catch { messages.append(error.localizedDescription) }
        do { _ = try await WordTimingUpdateService().prepare(archiveURL: url, tracks: [], directory: url) }
        catch { messages.append(error.localizedDescription) }
        XCTAssertEqual(messages, ["Файл не является ZIP-архивом.", "Файл не является ZIP-архивом."])
    }

    /// R3-IOS1-03: the archive opens, but a file inside it cannot be unpacked.
    func testADamagedFileInAnArchiveIsExplainedInTheInterfaceLanguage() async throws {
        useInterfaceLanguage("ru")
        let url = FileManager.default.temporaryDirectory.appending(path: "\(UUID()).zip")
        defer { try? FileManager.default.removeItem(at: url) }
        let content = Data((0..<20_000).map { _ in UInt8.random(in: 0..<16) })
        do {
            let archive = try Archive(url: url, accessMode: .create)
            try archive.addEntry(with: "manifest.json", type: .file, uncompressedSize: Int64(content.count), compressionMethod: .deflate) {
                content.subdata(in: Int($0)..<Int($0) + $1)
            }
        }
        var bytes = try Data(contentsOf: url)
        for index in 60..<2_000 { bytes[index] = 0xFF }
        try bytes.write(to: url)
        do { _ = try await BookImportService().previewArchive(url); XCTFail("A damaged file was accepted") }
        catch { XCTAssertEqual(error.localizedDescription, "Файл manifest.json в архиве повреждён: не совпала контрольная сумма.") }
        do { _ = try await WordTimingUpdateService().prepare(archiveURL: url, tracks: [], directory: url); XCTFail("A damaged file was accepted") }
        catch { XCTAssertEqual(error.localizedDescription, "Файл manifest.json в архиве повреждён: не совпала контрольная сумма.") }
    }

    /// R3-AND1-09: the error named the copy inside the app, "E32A4B7D-….mp3", instead of the chosen file.
    func testAnAudioErrorNamesTheChosenFile() async throws {
        useInterfaceLanguage("ru")
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let audio = folder.appending(path: "badaudio.mp3"), subtitles = folder.appending(path: "badaudio.srt")
        try Data("This is not a recording".utf8).write(to: audio)
        try Data("1\n00:00:00,000 --> 00:00:01,000\nDzień dobry\n".utf8).write(to: subtitles)
        let zip = folder.appending(path: "book.zip")
        do {
            let archive = try Archive(url: zip, accessMode: .create)
            try archive.addEntry(with: "badaudio.mp3", fileURL: audio)
        }
        var messages: [String] = []
        do { _ = try await BookImportService().previewFiles(audio: audio, text: nil) } catch { messages.append(error.localizedDescription) }
        do { _ = try await BookImportService().previewArchive(zip) } catch { messages.append(error.localizedDescription) }
        do { _ = try await MediaImportService().importFiles(media: audio, transcript: subtitles) } catch { messages.append(error.localizedDescription) }
        XCTAssertEqual(messages, ["Аудио нельзя воспроизвести: badaudio.mp3", "Аудио нельзя воспроизвести: badaudio.mp3",
                                  "Этот формат медиа нельзя воспроизвести на устройстве."])
    }

    /// R3-AND1-11: a new book is made of a text, a recording or both; the wizard takes no archives.
    func testTheQuickGuideOffersOnlyWhatTheWizardTakes() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appending(path: "App")
        let guide = try String(contentsOf: app.appending(path: "Views/OnboardingViews.swift"), encoding: .utf8)
        XCTAssertFalse(guide.contains("ZIP") || guide.contains("book package"), "The guide offers an archive for a new book")
    }

    /// R2-PAR-11: the reader shows these when a book has no usable length.
    func testBookTimelineErrorsAreShownInTheInterfaceLanguage() {
        let expected: [(BookTimeline.TimelineError, String, String)] = [
            (.noTracks, "В книге должна быть хотя бы одна дорожка.", "Książka musi mieć co najmniej jedną ścieżkę."),
            (.invalidDuration(trackID: "one"), "У дорожки one неверная длительность.", "Ścieżka one ma nieprawidłową długość."),
            (.invalidTotal, "Неверная общая длительность книги.", "Łączna długość książki jest nieprawidłowa."),
            (.invalidTime, "Неверное место в аудио.", "Nieprawidłowe miejsce w nagraniu."),
        ]
        for (error, russian, polish) in expected {
            useInterfaceLanguage("ru"); XCTAssertEqual(error.localizedDescription, russian)
            useInterfaceLanguage("pl"); XCTAssertEqual(error.localizedDescription, polish)
        }
    }

    func testSubtitleErrorsAreShownInTheInterfaceLanguage() {
        let stored = UserDefaults.standard.string(forKey: AppLanguage.key)
        defer { UserDefaults.standard.set(stored, forKey: AppLanguage.key) }
        let cases = ["1\n00:00:00,000 --> 00:00:01,000\n \n\n2\n00:00:01,000 --> 00:00:02,000\nKot": "A subtitle segment has no text.",
                     "1\n00:00:02,000 --> 00:00:01,000\nKot": "A subtitle segment has invalid timestamps."]
        for language in ["ru", "pl", "en"] {
            UserDefaults.standard.set(language, forKey: AppLanguage.key)
            for (srt, message) in cases {
                XCTAssertThrowsError(try TranscriptParser.parse(srt, extension: "srt")) {
                    XCTAssertEqual($0.localizedDescription, AppLanguage.text(message, language: language))
                    XCTAssertEqual($0.localizedDescription == message, language == "en")
                }
            }
        }
    }
}

extension XCTestCase {
    /// For a test that compares the text of an error, which follows the interface language chosen in Settings.
    func useInterfaceLanguage(_ language: String) {
        let stored = UserDefaults.standard.string(forKey: AppLanguage.key)
        addTeardownBlock { UserDefaults.standard.set(stored, forKey: AppLanguage.key) }
        UserDefaults.standard.set(language, forKey: AppLanguage.key)
    }
}
