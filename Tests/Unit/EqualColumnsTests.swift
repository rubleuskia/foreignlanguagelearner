import XCTest
@testable import ForeignLanguageLearner

final class EqualColumnsTests: XCTestCase {
    private func columns(_ count: Int, cell: CGFloat, width: CGFloat = 350) -> Int {
        EqualColumns.columns(count: count, cellWidth: cell, spacing: 8, width: width)
    }

    func testActionsTakeOneRowWhereTheyFitAndEvenRowsElsewhere() {
        XCTAssertEqual(columns(5, cell: 60), 5)
        XCTAssertEqual(columns(5, cell: 80), 3, "Three and two, not four and one")
        XCTAssertEqual(columns(4, cell: 80), 4)
        XCTAssertEqual(columns(4, cell: 100), 2)
        XCTAssertEqual(columns(3, cell: 100), 3)
        XCTAssertEqual(columns(2, cell: 100), 2)
        XCTAssertEqual(columns(1, cell: 100), 1)
        XCTAssertEqual(columns(3, cell: 400), 1, "A cell wider than the card has a row of its own")
    }
}
