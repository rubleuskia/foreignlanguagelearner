import XCTest
@testable import ForeignLanguageLearner

final class SearchQueryTests: XCTestCase {
    /// R3-IOS1-07, R3-IOS2-01: "ł" has no decomposition, so diacritic folding alone does not reach it.
    func testCaseAndDiacriticsDoNotMatter() {
        for (query, text) in [("laka", "Łąka o świcie"), ("ŁĄKA", "laka"), ("ksiezyc", "Żaba i księżyc"), ("dzien", "Dzień dobry"),
                              ("ёлка", "Елка"), ("i", "I")] {
            XCTAssertTrue(SearchQuery(query).matches(text), "\(query) finds \(text)")
        }
        XCTAssertFalse(SearchQuery("laka").matches("Lalka"))
    }

    /// R3-IOS1-08
    func testSpacesAroundTheQueryDoNotMatter() {
        XCTAssertTrue(SearchQuery(" lalka \n").matches("Lalka"))
        XCTAssertTrue(SearchQuery("mały książę").matches("Mały Książę"))
        XCTAssertFalse(SearchQuery("małyksiążę").matches("Mały Książę"), "A space inside the query is a part of it")
    }

    func testSpacesAloneAreNotAQuery() {
        for text in ["", "  "] {
            XCTAssertTrue(SearchQuery(text).isEmpty)
            XCTAssertTrue(SearchQuery(text).matches("Lalka"))
        }
    }
}
