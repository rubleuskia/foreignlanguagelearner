import AuthenticationServices
import StoreKit
import SwiftUI

/// Sign-in decides whose learning data is on screen; each account has its own isolated storage on this device.
struct AccountSection: View {
    @State private var account = AccountModel.shared
    @State private var confirmSignOut = false
    @State private var confirmDelete = false
    @State private var managesSubscription = false
    @State private var cloudSession = true
    @State private var isOperator = false
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        Section {
            if account.profile.isGuest {
                LabeledContent(AppLanguage.text("Account"), value: AppLanguage.text("Guest"))
                    .accessibilityIdentifier("account.guest")
                AppleSignInButton { signIn(with: .apple) }
                    .id(colorScheme) // The button's style is fixed when it is created.
                    .frame(maxWidth: .infinity, minHeight: 44, maxHeight: 44)
                    .accessibilityIdentifier("account.apple")
                Button(AppLanguage.text("Sign in with Google")) { signIn(with: .google) }
                    .accessibilityIdentifier("account.google")
            } else {
                LabeledContent(AppLanguage.text("Account"), value: account.profile.email ?? account.profile.name ?? account.profile.provider?.title ?? "")
                    .accessibilityIdentifier("account.signed-in")
                if !cloudSession {
                    Text(AppLanguage.text("The session has ended. Sign in again to restore the full library."))
                        .font(.caption).foregroundStyle(.orange)
                }
                if cloudSession {
                    Menu(AppLanguage.text("Switch account")) {
                        Button(AppLanguage.text("Sign in with Apple")) { signIn(with: .apple) }
                        Button(AppLanguage.text("Sign in with Google")) { signIn(with: .google) }
                    }
                } else if let provider = account.profile.provider {
                    Button(AppLanguage.text("Sign in again")) { signIn(with: provider) }
                }
                Button(AppLanguage.text("Sign out"), role: .destructive) { confirmSignOut = true }
                    // The bubble points at the view the dialog belongs to; over the section it hung at "Delete account".
                    .confirmationDialog(AppLanguage.text("Sign out?"), isPresented: $confirmSignOut, titleVisibility: .visible) {
                        Button(AppLanguage.text("Sign out"), role: .destructive) { Task { await account.signOut() } }
                    } message: {
                        Text(AppLanguage.text("This account's data stays on this device and returns when you sign in again. The app will show guest data."))
                    }
                if !isOperator {
                    Button(AppLanguage.text("Delete account"), role: .destructive) { confirmDelete = true }
                        .accessibilityIdentifier("account.delete")
                        .manageSubscriptionsSheet(isPresented: $managesSubscription)
                        .confirmationDialog(AppLanguage.text("Delete account?"), isPresented: $confirmDelete, titleVisibility: .visible) {
                            Button(AppLanguage.text("Delete account"), role: .destructive) { Task { await account.deleteAccount() } }
                                .accessibilityIdentifier("account.delete.confirm")
                            Button(AppLanguage.text("Manage subscription")) { managesSubscription = true }
                                .accessibilityIdentifier("account.delete.subscription")
                        } message: {
                            Text(AppLanguage.text("Your account, your messages to us and the files you uploaded are deleted from the server; the books, dictionary and progress of this account are deleted from this device. This cannot be undone. The account of the service you signed in with stays. A subscription is not cancelled: cancel it in the store where you bought it. Used free books and requests do not renew."))
                        }
                }
            }
            Text(AppLanguage.text("Each account keeps its own books, dictionary, progress and statistics on this device. Signing out shows guest data; account data stays on the device until you sign in again."))
                .font(.caption).foregroundStyle(.secondary)
            if let message = account.message { Text(message).font(.caption).foregroundStyle(.orange) }
            if account.busy { ProgressView() }
        } header: { Text(AppLanguage.text("Account")) }
        .disabled(account.busy)
        .task(id: account.profile.id) {
            cloudSession = await account.hasCloudSession()
            isOperator = await account.isOperator()
        }
        // An alert, not a dialog with an arrow: the question comes after the sign-in, not from a button of this screen.
        .alert(AppLanguage.text("Move guest data to this account?"), isPresented: Binding(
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

    private func signIn(with provider: SignInProvider) {
        Task { await account.signIn(with: provider); cloudSession = await account.hasCloudSession() }
    }
}

/// Apple's own button, as its guidelines ask. It takes the system language, not the interface language chosen in the app. The
/// sign-in itself goes through the hosted login, like Google's.
private struct AppleSignInButton: UIViewRepresentable {
    let action: () -> Void

    func makeUIView(context: Context) -> ASAuthorizationAppleIDButton {
        let button = ASAuthorizationAppleIDButton(type: .signIn, style: context.environment.colorScheme == .dark ? .white : .black)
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
