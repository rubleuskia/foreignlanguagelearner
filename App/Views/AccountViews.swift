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

    var body: some View {
        Section {
            if account.profile.isGuest {
                LabeledContent(AppLanguage.text("Account"), value: AppLanguage.text("Guest"))
                    .accessibilityIdentifier("account.guest")
                SignInButtons(signIn: signIn(with:)).padding(.vertical, 4)
                    // The line under a row of buttons was a stray piece at its edge.
                    .listRowSeparator(.hidden)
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
                            Text(AppLanguage.text("Your account, your messages to us and the files you uploaded are deleted from the server; the books, dictionary and progress of this account are deleted from this device. This cannot be undone. The account of the service you signed in with stays. A subscription is not cancelled: cancel it in the store where you bought it. Used free requests do not renew."))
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
        .guestTransferQuestion()
    }

    private func signIn(with provider: SignInProvider) {
        Task { await account.signIn(with: provider); cloudSession = await account.hasCloudSession() }
    }
}
