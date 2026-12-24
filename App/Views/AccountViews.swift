import SwiftUI

/// Sign-in decides whose learning data is on screen; each account has its own isolated storage on this device.
struct AccountSection: View {
    /// `AppLanguage.text` reads UserDefaults, which SwiftUI does not track: observing the key re-renders the section when the interface language changes.
    @AppStorage(AppLanguage.key) private var interfaceLanguage = "ru"
    @State private var account = AccountModel.shared
    @State private var confirmSignOut = false
    @State private var confirmDelete = false
    @State private var cloudSession = true
    @State private var isOperator = false

    var body: some View {
        Section {
            if account.profile.isGuest {
                LabeledContent(AppLanguage.text("Account"), value: AppLanguage.text("Guest"))
                    .accessibilityIdentifier("account.guest")
                Button(AppLanguage.text("Sign in with Google")) { Task { await account.signIn(); cloudSession = await account.hasCloudSession() } }
                    .accessibilityIdentifier("account.google")
            } else {
                LabeledContent(AppLanguage.text("Account"), value: account.profile.email ?? account.profile.name ?? "Google")
                    .accessibilityIdentifier("account.signed-in")
                if !cloudSession {
                    Text(AppLanguage.text("The Google session has ended. Sign in again to restore the full library."))
                        .font(.caption).foregroundStyle(.orange)
                }
                Button(AppLanguage.text(cloudSession ? "Switch Google account" : "Sign in again")) {
                    Task { await account.signIn(); cloudSession = await account.hasCloudSession() }
                }
                Button(AppLanguage.text("Sign out"), role: .destructive) { confirmSignOut = true }
                if !isOperator {
                    Button(AppLanguage.text("Delete account"), role: .destructive) { confirmDelete = true }
                        .accessibilityIdentifier("account.delete")
                        .confirmationDialog(AppLanguage.text("Delete account?"), isPresented: $confirmDelete, titleVisibility: .visible) {
                            Button(AppLanguage.text("Delete account"), role: .destructive) { Task { await account.deleteAccount() } }
                                .accessibilityIdentifier("account.delete.confirm")
                        } message: {
                            Text(AppLanguage.text("Your account, your messages to us and the files you uploaded are deleted from the server; the books, dictionary and progress of this account are deleted from this device. This cannot be undone. Your Google account stays. A subscription is not cancelled: cancel it in the store where you bought it. Used free books and requests do not renew."))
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
        .confirmationDialog(AppLanguage.text("Sign out?"), isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button(AppLanguage.text("Sign out"), role: .destructive) { Task { await account.signOut() } }
        } message: {
            Text(AppLanguage.text("This account's data stays on this device and returns when you sign in again. The app will show guest data."))
        }
        .confirmationDialog(AppLanguage.text("Move guest data to this account?"), isPresented: Binding(
            get: { account.transferOffer != nil }, set: { if !$0 { account.cancelTransfer() } }), titleVisibility: .visible,
            presenting: account.transferOffer) { offer in
            Button(AppLanguage.text("Move to account")) { Task { await account.resolveTransfer(offer, move: true) } }
            Button(AppLanguage.text("Keep with guest")) { Task { await account.resolveTransfer(offer, move: false) } }
            Button(AppLanguage.text("Cancel"), role: .cancel) { Task { await account.cancelSignIn() } }
        } message: { offer in
            Text(AppLanguage.format("Books, dictionary, progress and statistics created without an account can move to %@ once. After moving, the guest starts empty. If you keep them, they stay with the guest.",
                                    offer.email ?? "Google"))
        }
    }
}
