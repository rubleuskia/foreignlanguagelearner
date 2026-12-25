import SwiftUI
import XCTest
@testable import ForeignLanguageLearner

/// "YouTube" on a book and "3 day streak" are small text: 4.5:1 (WCAG AA) on the page and on a card.
/// The red of the system has 3.2:1 and its orange 2.1:1 on the light page.
final class MarkColorsTests: XCTestCase {
    func testTheMarksAreReadableInBothThemes() {
        for style in [UIUserInterfaceStyle.light, .dark] {
            let traits = UITraitCollection(userInterfaceStyle: style)
            for (name, mark) in [("YouTube", Theme.Mark.youtube), ("streak", Theme.Mark.streak)] {
                for (place, background) in [("page", Theme.UI.background), ("card", Theme.UI.surface)] {
                    let value = contrast(UIColor(mark).resolvedColor(with: traits), background.resolvedColor(with: traits))
                    XCTAssertGreaterThanOrEqual(value, 4.5, "\(name) on the \(place), \(style == .dark ? "dark" : "light")")
                }
            }
        }
    }

    private func contrast(_ a: UIColor, _ b: UIColor) -> Double {
        let values = [luminance(a), luminance(b)].sorted()
        return (values[1] + 0.05) / (values[0] + 0.05)
    }

    private func luminance(_ color: UIColor) -> Double {
        var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0
        color.getRed(&red, green: &green, blue: &blue, alpha: nil)
        func linear(_ value: CGFloat) -> Double { value <= 0.04045 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4) }
        return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
    }
}
