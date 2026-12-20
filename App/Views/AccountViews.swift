import SwiftUI

/// Sign-in decides whose learning data is on screen; each account has its own isolated storage on this device.
struct AccountSection: View {
    @State private var account = AccountModel.shared
    @State private var confirmSignOut = false

    var body: some View {
        Section {
            if account.profile.isGuest {
                LabeledContent(AppLanguage.text("Account"), value: AppLanguage.text("Guest"))
                    .accessibilityIdentifier("account.guest")
                if account.configuration != nil {
                    Button(AppLanguage.text("Sign in with Google")) { Task { await account.signIn() } }
                        .accessibilityIdentifier("account.google")
                } else {
                    Text(AppLanguage.text("Google sign-in is not configured in this build."))
                        .font(.caption).foregroundStyle(.secondary)
                }
            } else {
                LabeledContent(AppLanguage.text("Account"), value: account.profile.email ?? account.profile.name ?? "Google")
                    .accessibilityIdentifier("account.signed-in")
                Button(AppLanguage.text("Switch Google account")) { Task { await account.signIn() } }
                Button(AppLanguage.text("Sign out"), role: .destructive) { confirmSignOut = true }
            }
            Text(AppLanguage.text("Each account keeps its own books, dictionary, progress and statistics on this device. Signing out shows guest data; account data stays on the device until you sign in again."))
                .font(.caption).foregroundStyle(.secondary)
            if let message = account.message { Text(message).font(.caption).foregroundStyle(.orange) }
            if account.busy { ProgressView() }
        } header: { Text(AppLanguage.text("Account")) }
        .disabled(account.busy)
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
            Button(AppLanguage.text("Cancel"), role: .cancel) { account.cancelTransfer() }
        } message: { offer in
            Text(AppLanguage.format("Books, dictionary, progress and statistics created without an account can move to %@ once. After moving, the guest starts empty. If you keep them, they stay with the guest.",
                                    offer.email ?? "Google"))
        }
    }
}
