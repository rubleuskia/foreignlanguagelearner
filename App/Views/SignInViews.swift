import AuthenticationServices
import SwiftUI

/// The first screen of a new installation: the choice between an account and the guest. It is shown once per device; later the
/// same buttons are in Settings.
struct SignInWelcomeView: View {
    nonisolated static let shownKey = "account.welcome-shown.v1"
    @State private var account = AccountModel.shared
    let continueAsGuest: () -> Void

    var body: some View {
        // A short screen or large text scrolls; otherwise the choice stands at the bottom, under the thumb.
        GeometryReader { space in
            ScrollView {
                VStack(spacing: 32) {
                    Spacer(minLength: 0)
                    VStack(spacing: 16) {
                        Image(systemName: "books.vertical.fill").font(.system(size: 64)).foregroundStyle(Theme.accent)
                            .accessibilityHidden(true)
                        WholeWords(AppLanguage.text("Read and listen in a foreign language"))
                            .font(Theme.serif(.title)).foregroundStyle(Theme.textPrimary)
                            .accessibilityAddTraits(.isHeader)
                        Text("Sign in to open the whole catalog and translations with context.")
                            .foregroundStyle(Theme.textSecondary)
                    }
                    .multilineTextAlignment(.center)
                    Spacer(minLength: 0)
                    VStack(spacing: 12) {
                        SignInButtons { provider in Task { await account.signIn(with: provider) } }
                        Button(action: continueAsGuest) {
                            WholeWords(AppLanguage.text("Continue as a guest")).frame(maxWidth: .infinity, minHeight: 34)
                        }
                        .nativeSecondaryAction()
                        .accessibilityIdentifier("welcome.guest")
                        Text("Some features are not available to a guest. You can sign in later in Settings.")
                            .font(.footnote).foregroundStyle(Theme.textSecondary).multilineTextAlignment(.center)
                            .accessibilityIdentifier("welcome.guest-note")
                        if let message = account.message { Text(message).font(.footnote).foregroundStyle(.orange) }
                        if account.busy { ProgressView() }
                    }
                }
                .padding(24)
                .frame(maxWidth: 480)
                .frame(maxWidth: .infinity, minHeight: space.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
            .clipped() // Large text would run under the clock.
        }
        .background(Theme.background)
        .tint(Theme.accent)
        .disabled(account.busy)
        .guestTransferQuestion()
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("welcome")
    }
}

/// The same choice over the screen that needs an account, saying what for.
struct SignInSheet: View {
    let title: String
    let message: String
    /// The message is about model requests: the number of free ones follows it when the backend has given it to this device.
    var namesFreeRequests = false
    @Environment(\.dismiss) private var dismiss
    @State private var account = AccountModel.shared
    @State private var premium = PremiumModel.shared

    private var text: String {
        guard namesFreeRequests, let free = premium.limits?.trialRequests else { return AppLanguage.text(message) }
        return AppLanguage.text(message) + " " + AppLanguage.format("The first %d requests are free.", free)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    Image(systemName: "person.crop.circle").font(.system(size: 48)).foregroundStyle(Theme.accent).accessibilityHidden(true)
                    WholeWords(AppLanguage.text(title)).font(Theme.serif(.title2)).foregroundStyle(Theme.textPrimary)
                        .accessibilityAddTraits(.isHeader)
                    Text(text).foregroundStyle(Theme.textSecondary).accessibilityIdentifier("sign-in.message")
                    SignInButtons { provider in
                        // Another account rebuilds the app; the same one after an ended session only closes the sheet.
                        Task { await account.signIn(with: provider); if await account.hasCatalogAccess() { dismiss() } }
                    }
                    if let message = account.message { Text(message).font(.footnote).foregroundStyle(.orange) }
                    if account.busy { ProgressView() }
                }
                .multilineTextAlignment(.center)
                .padding(24).frame(maxWidth: 480).frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .background(Theme.background)
            .disabled(account.busy)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }.accessibilityIdentifier("sign-in.close")
                }
            }
        }
        .tint(Theme.accent)
        .guestTransferQuestion()
        .answerSheet()
    }
}

/// Both providers side by side as equals: Apple asks that no other button be more prominent than its own.
struct SignInButtons: View {
    static let height: CGFloat = 48
    static let cornerRadius: CGFloat = 10
    let signIn: (SignInProvider) -> Void
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        VStack(spacing: 12) {
            AppleSignInButton { signIn(.apple) }
                .id(colorScheme) // The button's style is fixed when it is created.
                .frame(maxWidth: .infinity, minHeight: Self.height, maxHeight: Self.height)
                .accessibilityIdentifier("account.apple")
            Button { signIn(.google) } label: {
                Text(AppLanguage.text("Sign in with Google"))
            }
            .buttonStyle(GoogleSignInButtonStyle())
            .accessibilityIdentifier("account.google")
        }
    }
}

/// The colours, the outline and the untinted "G" are those of Google's branding guidelines for its sign-in button.
private struct GoogleSignInButtonStyle: ButtonStyle {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        let dark = colorScheme == .dark
        let shape = RoundedRectangle(cornerRadius: SignInButtons.cornerRadius)
        HStack(spacing: 10) {
            Image("GoogleG").resizable().frame(width: 20, height: 20).accessibilityHidden(true)
            configuration.label
                .font(.title3.weight(.medium)).lineLimit(1).minimumScaleFactor(0.4)
                .foregroundStyle(dark ? Color(red: 0.89, green: 0.89, blue: 0.89) : Color(red: 0.12, green: 0.12, blue: 0.12))
        }
        .padding(.horizontal, 12)
        .frame(maxWidth: .infinity, minHeight: SignInButtons.height)
        .background(dark ? Color(red: 0.075, green: 0.075, blue: 0.08) : .white, in: shape)
        .overlay(shape.strokeBorder(dark ? Color(red: 0.56, green: 0.57, blue: 0.56) : Color(red: 0.45, green: 0.47, blue: 0.46)))
        .contentShape(shape)
        .opacity(configuration.isPressed || !isEnabled ? 0.6 : 1)
    }
}

/// Apple's own button, as its guidelines ask. It takes the system language, not the interface language chosen in the app. The
/// sign-in itself goes through the hosted login, like Google's.
private struct AppleSignInButton: UIViewRepresentable {
    let action: () -> Void

    func makeUIView(context: Context) -> ASAuthorizationAppleIDButton {
        let button = ASAuthorizationAppleIDButton(type: .signIn, style: context.environment.colorScheme == .dark ? .white : .black)
        button.cornerRadius = SignInButtons.cornerRadius
        button.addTarget(context.coordinator, action: #selector(Coordinator.tap), for: .touchUpInside)
        return button
    }
    func updateUIView(_ button: ASAuthorizationAppleIDButton, context: Context) {
        context.coordinator.action = action
        button.isEnabled = context.environment.isEnabled
    }
    func makeCoordinator() -> Coordinator { Coordinator(action: action) }

    @MainActor final class Coordinator: NSObject {
        var action: () -> Void
        init(action: @escaping () -> Void) { self.action = action }
        @objc func tap() { action() }
    }
}

private struct GuestTransferQuestion: ViewModifier {
    @State private var account = AccountModel.shared

    func body(content: Content) -> some View {
        // An alert, not a dialog with an arrow: the question comes after the sign-in, not from a button of this screen.
        content.alert(AppLanguage.text("Move guest data to this account?"), isPresented: Binding(
            get: { account.transferOffer != nil }, set: { if !$0 { account.cancelTransfer() } }),
            presenting: account.transferOffer) { offer in
            Button(AppLanguage.text("Move to account")) { Task { await account.resolveTransfer(offer, move: true) } }
            Button(AppLanguage.text("Keep with guest")) { Task { await account.resolveTransfer(offer, move: false) } }
            Button(AppLanguage.text("Cancel"), role: .cancel) { Task { await account.cancelSignIn() } }
        } message: { offer in
            Text(AppLanguage.format("Books, dictionary, progress and statistics created without an account can move to %@ once. After moving, the guest starts empty. If you keep them, they stay with the guest.",
                                    offer.email ?? offer.provider?.title ?? ""))
        }
    }
}

extension View {
    /// Asked by every screen that offers the sign-in: a new account may take the guest's data once.
    func guestTransferQuestion() -> some View { modifier(GuestTransferQuestion()) }
}
