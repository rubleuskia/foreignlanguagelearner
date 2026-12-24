import XCTest
@testable import ForeignLanguageLearner

final class InterfaceLanguageTests: XCTestCase {
    func testResolvedKeepsSupportedLanguagesAndFallsBackToRussian() {
        XCTAssertEqual(AppLanguage.resolved("ru"), "ru")
        XCTAssertEqual(AppLanguage.resolved("en"), "en")
        XCTAssertEqual(AppLanguage.resolved("pl"), "pl")
        XCTAssertEqual(AppLanguage.resolved("de"), "ru")
        XCTAssertEqual(AppLanguage.resolved(nil), "ru")
    }

    func testEffectiveLanguageFollowsTheStoredPreferenceOutsideUITests() {
        XCTAssertEqual(AppLanguage.effective("pl"), "pl")
        XCTAssertEqual(AppLanguage.effective(nil), "ru")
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
