import SwiftUI

struct ContextualTranslationSettingsView: View {
    @AppStorage(AppLanguage.key) private var interfaceLanguage = AppLanguage.deviceDefault
    @AppStorage(ContextAnalysisSettings.cloudAnalysisEnabledKey)
    private var cloudAnalysisEnabled = false
    @State private var account = AccountModel.shared

    var body: some View {
        Form { Group {
            AccountSection()
            Section {
                NavigationLink { PremiumView() } label: { Label(AppLanguage.text("Premium and free books"), systemImage: "star") }
                    .accessibilityIdentifier("settings.premium")
            }
            Section("Interface language") {
                Picker("Interface language", selection: $interfaceLanguage) {
                    Text("Русский").tag("ru")
                    Text("English").tag("en")
                    Text("Polski").tag("pl")
                }
                .accessibilityIdentifier("settings.interface-language")
            }
            OnboardingHelpSection()
            Section("Contextual translation") {
                Toggle("Enable cloud analysis", isOn: $cloudAnalysisEnabled)
                    .accessibilityIdentifier("settings.cloud-analysis")
                Text(AppLanguage.text(account.profile.isGuest
                    ? "Selected text and bounded context are sent through our backend to OpenAI. Sign in at the top of Settings to use it."
                    : "Selected text and bounded context are sent through our backend to OpenAI."))
                    .font(.caption).foregroundStyle(Theme.textSecondary)
                    .accessibilityIdentifier("settings.provider-description")
            }
            Section {
                NavigationLink { FeedbackView() } label: { Label(AppLanguage.text("Send feedback"), systemImage: "bubble.left.and.text.bubble.right") }
                    .accessibilityIdentifier("settings.feedback")
                NavigationLink { LicensesView() } label: { Label(AppLanguage.text("Licenses"), systemImage: "doc.text") }
                    .accessibilityIdentifier("settings.licenses")
            }
            Section { DisclosureGroup("Diagnostics") { ExportLogsButton() } }
        }.themeRows() }
        .nativeForm()
        .navigationTitle(AppLanguage.text("Settings"))
    }
}
