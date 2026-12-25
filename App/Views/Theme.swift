import SwiftUI
import UIKit

/// Editorial palette (direction 3 in docs/MOBILE_UX_REDESIGN.md): a warm dark page
/// and its warm-paper light variant. Every screen takes colours from here, so the
/// app follows the system appearance instead of forcing one.
///
/// Contrast against `background` (WCAG): textSecondary 6.0:1 dark / 5.4:1 light,
/// accent 9.8:1 dark / 5.3:1 light, onAccent on accent 9.8:1 / 5.7:1.
/// Increase Contrast strengthens secondary text and dividers.
enum Theme {
    enum UI {
        static let background = dynamic(light: 0xF7F2E8, dark: 0x15130F)
        static let surface = dynamic(light: 0xFFFCF5, dark: 0x221F19)
        static let divider = dynamic(light: 0xE2D8C6, dark: 0x2E2A23, highLight: 0xB8AC97, highDark: 0x5A5246)
        static let textPrimary = dynamic(light: 0x1F1B16, dark: 0xEFE8DC)
        static let textSecondary = dynamic(light: 0x6B6255, dark: 0x9C9283, highLight: 0x4A4238, highDark: 0xC4BAAA)
        static let readingText = dynamic(light: 0x2B2620, dark: 0xE4DCCD)
        static let accent = dynamic(light: 0x8A5A14, dark: 0xE8B36A)
        static let onAccent = dynamic(light: 0xFFFAF0, dark: 0x15130F)
        /// Text selection fill: strong enough to read as a selection on both pages.
        static let selection = UIColor { traits in
            traits.userInterfaceStyle == .dark
                ? UIColor(hex: 0xE8B36A, alpha: traits.accessibilityContrast == .high ? 0.5 : 0.36)
                : UIColor(hex: 0xE8B36A, alpha: traits.accessibilityContrast == .high ? 0.6 : 0.45)
        }
        /// The audio cue being spoken: quieter than a selection.
        static let activeCue = UIColor { traits in
            UIColor(hex: 0xE8B36A, alpha: traits.userInterfaceStyle == .dark ? 0.16 : 0.24)
        }
    }

    static let background = Color(uiColor: UI.background)
    static let surface = Color(uiColor: UI.surface)
    static let divider = Color(uiColor: UI.divider)
    static let textPrimary = Color(uiColor: UI.textPrimary)
    static let textSecondary = Color(uiColor: UI.textSecondary)
    static let readingText = Color(uiColor: UI.readingText)
    static let accent = Color(uiColor: UI.accent)
    static let onAccent = Color(uiColor: UI.onAccent)
    static let selection = Color(uiColor: UI.selection)
    /// A faint accent wash for the current row or a subtle filled control.
    static let accentWash = Color(uiColor: UIColor { traits in
        UIColor(hex: traits.userInterfaceStyle == .dark ? 0xE8B36A : 0x8A5A14, alpha: 0.12)
    })

    /// Answer colours: muted and warm, equal in weight, so neither answer looks preferred.
    enum Answer {
        static let negativeText = Color(uiColor: dynamic(light: 0x8C3B20, dark: 0xF0B9A4))
        static let negativeFill = Color(uiColor: dynamic(light: 0xF6E4DA, dark: 0x2C211D))
        static let negativeBorder = Color(uiColor: dynamic(light: 0xE0B9A6, dark: 0x4A3329))
        static let positiveText = Color(uiColor: dynamic(light: 0x6B4A12, dark: 0xF3C98D))
        static let positiveFill = Color(uiColor: dynamic(light: 0xF3E7CD, dark: 0x2C2619))
        static let positiveBorder = Color(uiColor: dynamic(light: 0xD9BE88, dark: 0x5A4728))
    }

    /// The red of a captured video and the orange of the streak: small words as well as icons, so each theme has its own
    /// shade. The same as `MarkColors` on Android.
    enum Mark {
        static let youtube = Color(uiColor: dynamic(light: 0xC62828, dark: 0xF2726B))
        static let streak = Color(uiColor: dynamic(light: 0x9C5200, dark: 0xE38A2E))
    }

    /// Serif for headings and book text; interface text stays in the system sans serif.
    static func serif(_ style: Font.TextStyle, weight: Font.Weight = .regular) -> Font {
        .system(style, design: .serif, weight: weight)
    }

    /// Serif sized by the phrase: a word gets the large size, a sentence a smaller one, so a saved sentence never
    /// fills half the screen and no long word is broken across lines. `prominent` is the card's leading text.
    static func phraseSerif(_ text: String, prominent: Bool) -> Font {
        let longestWord = text.split(whereSeparator: \.isWhitespace).map(\.count).max() ?? 0
        let style: Font.TextStyle = switch (text.count, longestWord) {
        case (...28, ...12): prominent ? .largeTitle : .title
        case (...70, ...16): prominent ? .title : .title2
        case (...160, _): prominent ? .title2 : .title3
        default: prominent ? .title3 : .body
        }
        return serif(style)
    }

    private static func dynamic(light: UInt32, dark: UInt32,
                                highLight: UInt32? = nil, highDark: UInt32? = nil) -> UIColor {
        UIColor { traits in
            let high = traits.accessibilityContrast == .high
            if traits.userInterfaceStyle == .dark { return UIColor(hex: high ? highDark ?? dark : dark) }
            return UIColor(hex: high ? highLight ?? light : light)
        }
    }

    /// UIKit chrome that SwiftUI does not reach: large navigation titles use the serif.
    @MainActor static func applyAppearance() {
        let descriptor = UIFont.preferredFont(forTextStyle: .largeTitle).fontDescriptor
            .withSymbolicTraits(.traitBold)?.withDesign(.serif)
            ?? UIFont.preferredFont(forTextStyle: .largeTitle).fontDescriptor
        let font = UIFontMetrics(forTextStyle: .largeTitle).scaledFont(for: UIFont(descriptor: descriptor, size: 34))
        UINavigationBar.appearance().largeTitleTextAttributes = [.font: font]
        // Equal segments cut a long title while a short one beside it has room to spare ("Do powtórki…" in the dictionary).
        UISegmentedControl.appearance().apportionsSegmentWidthsByContent = true
    }
}

extension UIColor {
    convenience init(hex: UInt32, alpha: CGFloat = 1) {
        self.init(red: CGFloat((hex >> 16) & 0xFF) / 255, green: CGFloat((hex >> 8) & 0xFF) / 255,
                  blue: CGFloat(hex & 0xFF) / 255, alpha: alpha)
    }
}

extension View {
    /// A thin hairline in place of a heavy card edge.
    func themeHairline(_ edge: VerticalEdge = .top) -> some View {
        overlay(alignment: edge == .top ? .top : .bottom) {
            Rectangle().fill(Theme.divider).frame(height: 1).accessibilityHidden(true)
        }
    }

    /// Form and list rows on the warm surface instead of the cool system grey.
    func themeRows() -> some View {
        listRowBackground(Theme.surface).listRowSeparatorTint(Theme.divider)
    }

    /// Uppercase small caption with letter spacing used above editorial headings.
    func themeEyebrow() -> some View {
        font(.caption.weight(.medium)).tracking(1.5).textCase(.uppercase).foregroundStyle(Theme.textSecondary)
    }
}
