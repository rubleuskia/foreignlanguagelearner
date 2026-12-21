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
}
