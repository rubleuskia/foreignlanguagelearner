import SwiftUI

/// The Settings tab: the account first, then what it gives, the translation, the language, the data and the help.
struct ContextualTranslationSettingsView: View {
    @AppStorage(AppLanguage.key) private var interfaceLanguage = AppLanguage.deviceDefault
    @AppStorage(ContextAnalysisSettings.cloudAnalysisEnabledKey)
    private var cloudAnalysisEnabled = false
    @Environment(\.modelContext) private var context
    @State private var asksReset = false
    @State private var resetResult: String?
    @State private var account = AccountModel.shared
    @State private var premium = PremiumModel.shared

    var body: some View {
        Form { Group {
            AccountSection()
            Section {
                NavigationLink { PremiumView() } label: {
                    Label {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(AppLanguage.text(premium.onSale && !premium.premium ? "Get Premium" : "Premium and free books"))
                            Text(premium.status).font(.caption).foregroundStyle(Theme.textSecondary)
                                .accessibilityIdentifier("settings.premium-status")
                        }
                    } icon: { Image(systemName: "star") }
                }
                .accessibilityIdentifier("settings.premium")
            }
            Section("Contextual translation") {
                Toggle("Enable cloud analysis", isOn: $cloudAnalysisEnabled)
                    .accessibilityIdentifier("settings.cloud-analysis")
                Text(AppLanguage.text(account.profile.isGuest
                    ? "Selected text and bounded context are sent through our backend to OpenAI. Sign in at the top of Settings to use it."
                    : "Selected text and bounded context are sent through our backend to OpenAI."))
                    .font(.caption).foregroundStyle(Theme.textSecondary)
                    .accessibilityIdentifier("settings.provider-description")
                Button(AppLanguage.text("Reset saved answers"), role: .destructive) { asksReset = true }
                    .accessibilityIdentifier("settings.reset-answers")
                Text(resetResult ?? AppLanguage.format("Answers are kept on this device for %d days and do not use requests again.", AnswerCache.days))
                    .font(.caption).foregroundStyle(Theme.textSecondary)
                    .accessibilityIdentifier("settings.answers-status")
            }
            Section("Interface language") {
                Picker("Interface language", selection: $interfaceLanguage) {
                    Text("Русский").tag("ru")
                    Text("English").tag("en")
                    Text("Polski").tag("pl")
                }
                .accessibilityIdentifier("settings.interface-language")
            }
            Section {
                NavigationLink { LibraryBackupView() } label: { Label(AppLanguage.text("Library backup"), systemImage: "arrow.up.arrow.down") }
                    .accessibilityIdentifier("library.backup")
            }
            OnboardingHelpSection()
            Section {
                NavigationLink { FeedbackView() } label: { Label(AppLanguage.text("Send feedback"), systemImage: "bubble.left.and.text.bubble.right") }
                    .accessibilityIdentifier("settings.feedback")
                NavigationLink { LicensesView() } label: { Label(AppLanguage.text("Licenses"), systemImage: "doc.text") }
                    .accessibilityIdentifier("settings.licenses")
            }
            Section { DisclosureGroup("Diagnostics") { ExportLogsButton() } }
        }.themeRows() }
        .nativeForm()
        .alert(AppLanguage.text("Reset saved answers?"), isPresented: $asksReset) {
            Button(AppLanguage.text("Reset"), role: .destructive, action: resetAnswers)
            Button(AppLanguage.text("Cancel"), role: .cancel) {}
        } message: {
            Text(AppLanguage.text("Every phrase in the dictionary translated by the model, precise translations included, will ask for its translation again when you open it, and so will the pages of your books. This uses requests. Translations you wrote yourself stay."))
        }
        .interfaceTitle("Settings")
        .task(id: account.profile.id) { await premium.refresh() }
    }

    private func resetAnswers() {
        do {
            try AnswerCache.reset(in: context)
            resetResult = AppLanguage.text("Saved answers were reset.")
        } catch { resetResult = AppLanguage.text("Could not reset the saved answers. Try again.") }
    }
}
