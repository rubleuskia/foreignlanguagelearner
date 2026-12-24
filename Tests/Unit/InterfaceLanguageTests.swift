import XCTest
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
