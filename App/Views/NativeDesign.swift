import SwiftUI
import UIKit

/// Shared hierarchy across library, forms and practice. Colours come from `Theme`;
/// system controls supply Liquid Glass on iOS 26 and a native appearance on iOS 18.
enum NativeDesign {
    static let page = Theme.background
    static let surface = Theme.surface
    static let cornerRadius: CGFloat = 24
}

extension View {
    func nativePrimaryAction() -> some View { modifier(NativePrimaryAction()) }
    func nativeSecondaryAction() -> some View {
        font(.body.weight(.medium))
            .frame(minHeight: 44)
            .buttonStyle(.bordered)
            .modifier(NativeActionShape())
    }
    func nativeForm() -> some View {
        scrollContentBackground(.hidden)
            .background(NativeDesign.page)
            .navigationBarTitleDisplayMode(.inline)
    }
    func nativeFloatingSurface() -> some View { modifier(NativeFloatingSurface()) }
}

/// The title of a form that has an action on both sides of its navigation bar. Between "Отмена" and "Импортировать" the bar
/// leaves room for half a word, so such a title is the first thing in the form instead.
struct FormHeading: View {
    private let key: String

    init(_ key: String) { self.key = key }

    var body: some View {
        Section {} header: {
            WholeWords(AppLanguage.text(key))
                .font(Theme.serif(.title2)).foregroundStyle(Theme.textPrimary).textCase(nil)
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isHeader)
        }
    }
}

/// One of several icons in a navigation bar. The bar does not grow with the text, but the icons did and left "Библиот…" of
/// the title beside them. The system draws the items of a bar in its own size, so the icons share one item, an `HStack`.
/// Only the icon keeps its size: a screen opened from it has the chosen one.
struct ToolbarIcon: View {
    private let title: LocalizedStringKey
    private let systemImage: String

    init(_ title: LocalizedStringKey, systemImage: String) { self.title = title; self.systemImage = systemImage }

    var body: some View {
        Label(title, systemImage: systemImage).labelStyle(.iconOnly)
            // The style of a bar button adds its own margins: the taps are 48 points apart.
            .frame(minWidth: 35, minHeight: 44).contentShape(Rectangle())
            .dynamicTypeSize(...DynamicTypeSize.large)
    }
}

/// At the largest text sizes a label takes several lines, and the round ends of a capsule cut into the first and the last one.
private struct NativeActionShape: ViewModifier {
    @Environment(\.dynamicTypeSize) private var typeSize
    func body(content: Content) -> some View {
        content.buttonBorderShape(typeSize.isAccessibilitySize ? .roundedRectangle(radius: NativeDesign.cornerRadius) : .capsule)
    }
}

private struct NativePrimaryAction: ViewModifier {
    @ViewBuilder func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.font(.body.weight(.semibold))
                .foregroundStyle(Theme.onAccent)
                .controlSize(.large)
                .buttonStyle(.glassProminent)
                .modifier(NativeActionShape())
        } else {
            content.font(.body.weight(.semibold))
                .foregroundStyle(Theme.onAccent)
                .controlSize(.large)
                .buttonStyle(.borderedProminent)
                .modifier(NativeActionShape())
        }
    }
}

private struct NativeFloatingSurface: ViewModifier {
    @ViewBuilder func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.glassEffect(.regular, in: RoundedRectangle(cornerRadius: NativeDesign.cornerRadius))
        } else {
            content.background(.regularMaterial, in: RoundedRectangle(cornerRadius: NativeDesign.cornerRadius))
        }
    }
}

struct NativeBookCover: View {
    let item: LearningItem
    var large = false

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 8).fill(Color.accentColor.opacity(0.10))
            Image(systemName: item.mediaKind == "video" ? "play.rectangle" : "book.closed")
                .font(large ? .largeTitle : .title2)
                .foregroundStyle(.tint)
        }
        .frame(width: large ? 72 : 48, height: large ? 96 : 64)
        .accessibilityHidden(true)
    }
}

/// Serif typography is confined to reading; controls retain the system sans serif.
enum ReadingTypography {
    static func font(compatibleWith traits: UITraitCollection, scale: Double = 1) -> UIFont {
        let descriptor = UIFont.systemFont(ofSize: 21).fontDescriptor.withDesign(.serif)
            ?? UIFont.systemFont(ofSize: 21).fontDescriptor
        return UIFontMetrics(forTextStyle: .body).scaledFont(
            for: UIFont(descriptor: descriptor, size: 21 * min(max(scale, 0.75), 1.75)), compatibleWith: traits)
    }

    static func paragraph(compatibleWith traits: UITraitCollection) -> NSParagraphStyle {
        let paragraph = NSMutableParagraphStyle()
        let metrics = UIFontMetrics(forTextStyle: .body)
        paragraph.lineSpacing = metrics.scaledValue(for: 6, compatibleWith: traits)
        paragraph.paragraphSpacing = metrics.scaledValue(for: 14, compatibleWith: traits)
        return paragraph
    }
}

struct NativeTransportControls: View {
    let isPlaying: Bool
    let back: () -> Void
    let toggle: () -> Void
    let forward: () -> Void

    var body: some View {
        HStack(spacing: 28) {
            Button(action: back) {
                Image(systemName: "gobackward.10").font(.title3)
                    .frame(width: 44, height: 44)
            }
            .accessibilityLabel("Back 10 seconds")
            playButton
                .accessibilityLabel(isPlaying ? "Pause" : "Play")
            Button(action: forward) {
                Image(systemName: "goforward.10").font(.title3)
                    .frame(width: 44, height: 44)
            }
            .accessibilityLabel("Forward 10 seconds")
        }
        .buttonStyle(.borderless)
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder private var playButton: some View {
        if #available(iOS 26.0, *) {
            Button(action: toggle) { playLabel.foregroundStyle(Theme.onAccent) }
                .buttonStyle(.glassProminent).buttonBorderShape(.circle)
        } else {
            Button(action: toggle) { playLabel.foregroundStyle(Theme.onAccent) }
                .buttonStyle(.borderedProminent).buttonBorderShape(.circle)
        }
    }

    private var playLabel: some View {
        Image(systemName: isPlaying ? "pause.fill" : "play.fill")
            .font(.title3.weight(.semibold))
            .frame(width: 40, height: 40)
    }
}

extension View {
    /// Half the screen first on iPhone, where a pull makes it whole. On iPad half a window cut the text and the buttons, so the
    /// sheet is whole at once; `page` also gives it the height of the screen.
    func answerSheet(page: Bool = false, wholeAtOnce: Bool = false) -> some View { modifier(AnswerSheet(page: page, wholeAtOnce: wholeAtOnce)) }
}

private struct AnswerSheet: ViewModifier {
    let page: Bool
    let wholeAtOnce: Bool
    private var pad: Bool { UIDevice.current.userInterfaceIdiom == .pad }

    func body(content: Content) -> some View {
        let sized = content.presentationDetents(pad || wholeAtOnce ? [.large] : [.medium, .large])
        if pad, page { sized.presentationSizing(.page) } else { sized }
    }
}
