import SwiftUI

/// The question before the first request to the model: what is sent and to whom, with a plain refusal. It opens by itself once per
/// account, at the first Explain or Ask; after a refusal only the learner's own tap opens it again.
private struct CloudConsentQuestion: ViewModifier {
    @AppStorage(ContextAnalysisSettings.consentAskedKey) private var asked = false
    let needed: Bool
    let onRefuse: () -> Void
    let onConsent: () -> Void
    @State private var isShown = false

    func body(content: Content) -> some View {
        content
            .onChange(of: needed, initial: true) { _, needed in if needed, !asked { isShown = true } }
            .cloudConsentAlert($isShown, onRefuse: onRefuse, onConsent: onConsent)
    }
}

private struct CloudConsentAlert: ViewModifier {
    @AppStorage(ContextAnalysisSettings.consentAskedKey) private var asked = false
    @Binding var isShown: Bool
    let onRefuse: () -> Void
    let onConsent: () -> Void

    func body(content: Content) -> some View {
        content.alert(AppLanguage.text("Turn on contextual translation?"), isPresented: $isShown) {
            Button(AppLanguage.text("Turn on")) {
                asked = true
                ContextAnalysisSettings.setCloudAnalysisEnabled(true)
                onConsent()
            }
            Button(AppLanguage.text("Not now"), role: .cancel) { asked = true; onRefuse() }
        } message: {
            Text(AppLanguage.text("The selected text and the sentences around it are sent through our server to OpenAI, which writes the translation, the explanation or the answer. You can turn this off in Settings at any time."))
        }
    }
}

extension View {
    /// `needed` is a failure for want of the consent (`ContextAnalysisError.needsConsent`); `onConsent` repeats the request.
    func cloudConsentQuestion(when needed: Bool, onRefuse: @escaping () -> Void = {}, onConsent: @escaping () -> Void) -> some View {
        modifier(CloudConsentQuestion(needed: needed, onRefuse: onRefuse, onConsent: onConsent))
    }

    func cloudConsentAlert(_ isShown: Binding<Bool>, onRefuse: @escaping () -> Void = {}, onConsent: @escaping () -> Void) -> some View {
        modifier(CloudConsentAlert(isShown: isShown, onRefuse: onRefuse, onConsent: onConsent))
    }
}

/// Beside a failure that another attempt does not fix (`ContextAnalysisError.needsSetup`): asks for the consent when only it is
/// missing, otherwise opens the help. `retry` runs when the reason may be gone.
struct TranslationSetupButton: View {
    let error: ContextAnalysisError?
    let identifier: String
    let retry: () -> Void
    @State private var showsHelp = false
    @State private var asksConsent = false
    @State private var signsIn = false

    @ViewBuilder var body: some View {
        if error?.needsConsent == true {
            Button("Turn on contextual translation", systemImage: "text.bubble") { asksConsent = true }
                .accessibilityIdentifier("\(identifier).consent")
                .cloudConsentAlert($asksConsent, onConsent: retry)
        } else if AccountModel.shared.profile.isGuest {
            Button("Sign in", systemImage: "person.crop.circle") { signsIn = true }
                .nativePrimaryAction()
                .accessibilityIdentifier("\(identifier).sign-in")
                .sheet(isPresented: $signsIn, onDismiss: retry) {
                    SignInSheet(title: "Sign in to get translations with context",
                                message: "Contextual translation with notes on grammar and word use. The first 100 requests are free.")
                }
            help
        } else { help }
    }

    private var help: some View {
        Button("How to get translations", systemImage: "questionmark.circle") { showsHelp = true }
            .accessibilityIdentifier(identifier)
            .sheet(isPresented: $showsHelp, onDismiss: retry) {
                NavigationStack {
                    TranslationHelpView()
                        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { showsHelp = false } } }
                }
            }
    }
}
