import XCTest
@testable import ForeignLanguageLearner

/// R3-PAR-06
final class SuggestedTitleTests: XCTestCase {
    func testTheSuggestionFollowsTheFile() {
        var title = SuggestedTitle()
        title.suggest("Alpha"); XCTAssertEqual(title.text, "Alpha")
        title.suggest("Beta"); XCTAssertEqual(title.text, "Beta")
    }

    func testATypedTitleStays() {
        var title = SuggestedTitle()
        title.suggest("Alpha")
        title.text = "My own title"
        title.suggest("Beta"); title.suggest("Gamma")
        XCTAssertEqual(title.text, "My own title")
        title.text = ""
        title.suggest("Delta"); XCTAssertEqual(title.text, "Delta")
    }
}
