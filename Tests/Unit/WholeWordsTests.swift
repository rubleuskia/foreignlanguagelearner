import SwiftUI
import UIKit
import XCTest
@testable import ForeignLanguageLearner

/// R2-IOS1-03, IOS1-02, IOS2-06: at accessibility sizes a word wider than its line was broken by letters.
@MainActor final class WholeWordsTests: XCTestCase {
    private func size(_ view: some View, width: CGFloat, _ typeSize: DynamicTypeSize) -> CGSize {
        UIHostingController(rootView: view.font(.title2).dynamicTypeSize(typeSize))
            .sizeThatFits(in: CGSize(width: width, height: .greatestFiniteMagnitude))
    }

    func testAWordWiderThanTheLineBecomesSmallerInsteadOfBreaking() {
        for typeSize in [DynamicTypeSize.accessibility1, .accessibility5] {
            let word = "Приключения", line = size(Text(word), width: 2_000, typeSize)
            let narrow = line.width * 0.7
            XCTAssertGreaterThan(size(Text(word), width: narrow, typeSize).height, line.height * 1.5, "Plain text breaks the word")
            XCTAssertLessThan(size(WholeWords(word), width: narrow, typeSize).height, line.height * 1.1)
        }
    }

    func testTextStillWrapsBetweenWordsAtTheChosenSize() {
        let line = size(Text("Все"), width: 2_000, .accessibility5), word = size(Text("книги"), width: 2_000, .accessibility5)
        let wrapped = size(WholeWords("Все книги"), width: word.width + 4, .accessibility5)
        XCTAssertEqual(wrapped.height, line.height * 2, accuracy: line.height * 0.2)
    }

    func testOrdinarySizesLookLikePlainText() {
        for width in [60, 120, 2_000] as [CGFloat] {
            for typeSize in [DynamicTypeSize.large, .xxxLarge] {
                XCTAssertEqual(size(WholeWords("Все книги"), width: width, typeSize), size(Text("Все книги"), width: width, typeSize))
            }
        }
    }
}
