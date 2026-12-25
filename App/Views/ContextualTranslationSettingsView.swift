import SwiftUI

/// The Settings tab: the account first, then what it gives, the translation, the language, the data and the help.
struct ContextualTranslationSettingsView: View {
    @AppStorage(AppLanguage.key) private var interfaceLanguage = AppLanguage.deviceDefault
    @AppStorage(ContextAnalysisSettings.cloudAnalysisEnabledKey)
    private var cloudAnalysisEnabled = false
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
                            if let status = premium.status {
                                Text(status).font(.caption).foregroundStyle(Theme.textSecondary)
                                    .accessibilityIdentifier("settings.premium-status")
                            }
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
        .interfaceTitle("Settings")
        .task(id: account.profile.id) { await premium.refresh() }
    }
}
