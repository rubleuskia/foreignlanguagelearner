import SwiftUI

/// One place that says where translations come from and offers the next step for each source. Opened from the
/// toast after saving a phrase, from the Explain sheet and from a phrase without a translation, so a learner who
/// has no language pack and no account never has to find the answer in Settings.
struct TranslationHelpView: View {
    @AppStorage(ContextAnalysisSettings.cloudAnalysisEnabledKey) private var cloudAnalysisEnabled = false
    @State private var account = AccountModel.shared
    /// Opens the phrase's own translation editor, when the help is shown from a phrase.
    var onEnterManually: (() -> Void)? = nil

    var body: some View {
        Form { Group {
            Section {
                Text(AppLanguage.text("Phrases need a Russian translation before practice. There are three ways to get one; any of them is enough."))
                    .font(.subheadline).foregroundStyle(Theme.textSecondary)
            }
            Section {
                Text(AppLanguage.text("Contextual translation with notes on grammar and word use. The first 100 requests are free."))
                if !account.profile.isGuest {
                    Toggle(AppLanguage.text("Enable cloud analysis"), isOn: $cloudAnalysisEnabled)
                        .accessibilityIdentifier("translation-help.cloud-analysis")
                }
            } header: { Text(AppLanguage.text("1. Your account")) } footer: {
                Text(AppLanguage.text("Selected text and bounded context are sent through our backend to OpenAI."))
            }
            AccountSection()
            Section {
                Text(AppLanguage.text("Ordinary word translation into Russian works offline with Apple Translate. iOS offers to download the language the first time it is needed; it can also be added in iOS Settings → Apps → Translate → Downloaded languages."))
            } header: { Text(AppLanguage.text("2. Apple language pack")) }
            Section {
                Text(AppLanguage.text("Type the translation yourself on the phrase page. The phrase then joins practice at once."))
                if let onEnterManually {
                    Button(AppLanguage.text("Enter my own"), action: onEnterManually)
                        .accessibilityIdentifier("translation-help.enter-own")
                }
            } header: { Text(AppLanguage.text("3. Your own translation")) }
        }.themeRows() }
        .nativeForm()
        .navigationTitle(AppLanguage.text("How to get translations"))
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Beside a failure that another attempt does not fix (`ContextAnalysisError.needsSetup`). `retry` runs when the help closes:
/// the learner may have signed in or enabled the analysis there.
struct TranslationHelpButton: View {
    let identifier: String
    let retry: () -> Void
    @State private var isShown = false

    var body: some View {
        Button("How to get translations", systemImage: "questionmark.circle") { isShown = true }
            .accessibilityIdentifier(identifier)
            .sheet(isPresented: $isShown, onDismiss: retry) {
                NavigationStack {
                    TranslationHelpView()
                        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { isShown = false } } }
                }
            }
    }
}
