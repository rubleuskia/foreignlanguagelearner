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
            .buttonBorderShape(.capsule)
    }
    func nativeForm() -> some View {
        scrollContentBackground(.hidden)
            .background(NativeDesign.page)
            .navigationBarTitleDisplayMode(.inline)
    }
    func nativeFloatingSurface() -> some View { modifier(NativeFloatingSurface()) }
}

private struct NativePrimaryAction: ViewModifier {
    @ViewBuilder func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.font(.body.weight(.semibold))
                .foregroundStyle(Theme.onAccent)
                .controlSize(.large)
                .buttonStyle(.glassProminent)
                .buttonBorderShape(.capsule)
        } else {
            content.font(.body.weight(.semibold))
                .foregroundStyle(Theme.onAccent)
                .controlSize(.large)
                .buttonStyle(.borderedProminent)
                .buttonBorderShape(.capsule)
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

struct ReaderFontSizeMenu: View {
    @AppStorage("reader.font-scale") private var scale = 1.0

    var body: some View {
        Menu {
            Button("Smaller text", systemImage: "textformat.size.smaller") { scale = max(0.75, scale - 0.125) }
                .disabled(scale <= 0.75)
            Button("Larger text", systemImage: "textformat.size.larger") { scale = min(1.75, scale + 0.125) }
                .disabled(scale >= 1.75)
            Button("Default text size") { scale = 1 }
        } label: {
            Image(systemName: "textformat.size")
                .frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel("Text size")
        .accessibilityValue(scale.formatted(.percent.precision(.fractionLength(0))))
        .accessibilityIdentifier("reader.text-size")
    }
}
