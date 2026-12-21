import SwiftUI

struct ContextualTranslationSettingsView: View {
    @AppStorage(AppLanguage.key) private var interfaceLanguage = "ru"
    @AppStorage(ContextAnalysisSettings.cloudAnalysisEnabledKey)
    private var cloudAnalysisEnabled = false
    @AppStorage(CloudProviderMode.key) private var providerMode = CloudProviderMode.account.rawValue

    var body: some View {
        Form { Group {
            AccountSection()
            Section("Interface language") {
                Picker("Interface language", selection: $interfaceLanguage) {
                    Text("Русский").tag("ru")
                    Text("English").tag("en")
                }
                .accessibilityIdentifier("settings.interface-language")
            }
            OnboardingHelpSection()
            CloudAccountSection()
            Section("Contextual translation") {
                Toggle("Enable cloud analysis", isOn: $cloudAnalysisEnabled)
                    .accessibilityIdentifier("settings.cloud-analysis")
                Picker("Translation service", selection: $providerMode) {
                    Text(AppLanguage.text("Google account")).tag(CloudProviderMode.account.rawValue)
                    Text(AppLanguage.text("Subscription")).tag(CloudProviderMode.subscription.rawValue)
                }
                .accessibilityIdentifier("settings.provider-mode")
                Text(AppLanguage.text(providerMode == CloudProviderMode.subscription.rawValue
                    ? "Selected text and bounded context are sent through our backend to OpenAI. Successful results remain recoverable for 24 hours."
                    : "Selected text and bounded context are sent through our backend to OpenAI. Sign in with Google at the top of Settings to use it."))
                    .font(.caption).foregroundStyle(Theme.textSecondary)
                    .accessibilityIdentifier("settings.provider-description")
            }
            Section { DisclosureGroup("Diagnostics") { ExportLogsButton() } }
        }.themeRows() }
        .nativeForm()
        .navigationTitle(AppLanguage.text("Settings"))
    }
}
