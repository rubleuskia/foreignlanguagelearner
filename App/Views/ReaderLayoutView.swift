import SwiftUI

enum ReaderTextLayout: String, CaseIterable {
    case pages
    case vertical

    var title: String {
        switch self {
        case .pages: "Book pages"
        case .vertical: "Vertical scrolling"
        }
    }
}

/// Both layouts work in the original document offsets and open at the same place, so changing presentation
/// restores the same passage without changing selections or audio timing.
struct ReaderLayoutView: View {
    let reader: TranscriptTextView
    var onFollowAudio: (() -> Void)?
    /// The selection dock lies over the offer to follow the audio, so the offer waits until the dock closes.
    var followCovered = false
    @AppStorage("reader.text-layout") private var layout = ReaderTextLayout.pages.rawValue
    /// Until the text is laid out there is nothing to offer.
    @State private var audioOnScreen = true

    var body: some View {
        content.onChange(of: layout) { _, _ in reader.onSelectionChange?(nil) }
    }

    private var scrollingText: TranscriptTextView {
        var text = reader
        text.onAudioOnScreenChanged = { audioOnScreen = $0 }
        return text
    }

    @ViewBuilder private var content: some View {
        if layout == ReaderTextLayout.vertical.rawValue {
            VStack(spacing: 0) {
                scrollingText
                if let onFollowAudio, reader.document.segments.contains(where: { $0.start != nil }) {
                    // The hidden copy keeps the room, so the text does not move when the offer appears.
                    FollowAudioButton {}.hidden().overlay {
                        if !reader.following, !followCovered, !audioOnScreen { FollowAudioButton(action: onFollowAudio) }
                    }
                    .frame(minHeight: 44)
                }
            }
        } else {
            BookPagedTranscriptView(reader: reader, onFollowAudio: onFollowAudio, followCovered: followCovered)
        }
    }
}

/// At accessibility text sizes the words would take several lines from the book, so the symbol stands alone;
/// VoiceOver reads the same name.
struct FollowAudioButton: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let action: () -> Void

    var body: some View {
        let button = Button("Follow audio", systemImage: "arrow.down.to.line", action: action).nativeSecondaryAction()
        if typeSize.isAccessibilitySize { button.labelStyle(.iconOnly) } else { button }
    }
}
