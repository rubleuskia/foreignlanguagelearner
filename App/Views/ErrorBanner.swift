import SwiftUI

extension View {
    /// The error of a form, kept above its lower edge however far the form is scrolled: at the end of a long form nobody saw
    /// it, and the button looked dead. `actions` stand under the message.
    func errorBanner(_ message: String?, identifier: String, @ViewBuilder actions: () -> some View = { EmptyView() }) -> some View {
        safeAreaInset(edge: .bottom, spacing: 0) {
            if let message { ErrorBanner(message: message, identifier: identifier, actions: actions()) }
        }
        .announcesError(message)
    }

    /// VoiceOver reads an error when it appears, wherever its focus is.
    func announcesError(_ message: String?) -> some View {
        onChange(of: message, initial: true) {
            guard let message else { return }
            var announcement = AttributedString(message)
            // The words about the pressed button would silence an ordinary announcement.
            announcement.accessibilitySpeechAnnouncementPriority = .high
            AccessibilityNotification.Announcement(announcement).post()
        }
    }
}

private struct ErrorBanner<Actions: View>: View {
    let message: String
    let identifier: String
    let actions: Actions
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @State private var textHeight: CGFloat = 0
    /// A long message in large text scrolls inside the banner and leaves the form in sight.
    private var maximumHeight: CGFloat { verticalSizeClass == .compact ? 88 : 220 }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ScrollView {
                HStack(alignment: .firstTextBaseline, spacing: 10) {
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.red).accessibilityHidden(true)
                    Text(message).foregroundStyle(Theme.textPrimary).accessibilityIdentifier(identifier)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .font(.subheadline)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { textHeight = $0 }
            }
            .frame(height: min(textHeight, maximumHeight))
            .scrollBounceBehavior(.basedOnSize)
            actions.font(.subheadline.weight(.semibold))
        }
        .padding(.horizontal, 20).padding(.vertical, 14)
        .background(Theme.surface)
        .themeHairline()
    }
}
