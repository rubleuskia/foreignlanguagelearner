import SwiftUI

/// One place that says where translations come from. The next step for this learner comes first, the ways that need no account
/// below it. Opened from the toast after saving a phrase, from the Explain sheet and from a phrase without a translation, so a
/// learner who has no language pack and no account never has to find the answer in Settings.
struct TranslationHelpView: View {
    @AppStorage(ContextAnalysisSettings.cloudAnalysisEnabledKey) private var cloudAnalysisEnabled = false
    @State private var account = AccountModel.shared
    @State private var cloudSession = true
    @State private var premium = PremiumModel.shared
    @State private var premiumLimit: LibraryLimit?
    /// Opens the phrase's own translation editor, when the help is shown from a phrase.
    var onEnterManually: (() -> Void)? = nil

    enum Step: Equatable { case signIn, turnOn, ready, usedUp(ContextAnalysisError) }
    static func step(signedIn: Bool, cloudAnalysis: Bool, allowance: LibraryAllowance?) -> Step {
        if !signedIn { return .signIn }
        if !cloudAnalysis { return .turnOn }
        guard let allowance, let requests = allowance.modelRequests, requests.remaining <= 0 else { return .ready }
        return .usedUp(allowance.premium ? .monthlyLimitReached : .trialExhausted)
    }
    private var step: Step {
        Self.step(signedIn: !account.profile.isGuest && cloudSession, cloudAnalysis: cloudAnalysisEnabled, allowance: premium.allowance)
    }

    var body: some View {
        Form { Group {
            Section { mainStep }
            Section {
                way("Apple language pack", systemImage: "arrow.down.circle",
                    text: "Ordinary word translation into Russian works offline with Apple Translate. iOS offers to download the language the first time it is needed; it can also be added in iOS Settings → Apps → Translate → Downloaded languages.")
                way("Your own translation", systemImage: "pencil",
                    text: "Type the translation yourself on the phrase page. The phrase then joins practice at once.")
                if let onEnterManually {
                    Button(AppLanguage.text("Enter my own"), action: onEnterManually)
                        .accessibilityIdentifier("translation-help.enter-own")
                }
            } header: { Text(AppLanguage.text("Without an account")) }
        }.themeRows() }
        .nativeForm()
        .navigationTitle(AppLanguage.text("How to get translations"))
        .navigationBarTitleDisplayMode(.inline)
        .task(id: account.profile.id) {
            cloudSession = await account.hasCloudSession()
            await premium.refresh()
        }
        .premiumOfferSheet($premiumLimit) { }
        .guestTransferQuestion()
    }

    /// The number of free requests is named when the backend has given it to this device.
    private var signInNote: String {
        let note = AppLanguage.text("Contextual translation with notes on grammar and word use.")
        guard let free = PremiumModel.shared.limits?.trialRequests else { return note }
        return note + " " + AppLanguage.format("The first %d requests are free.", free)
    }

    private var mainStep: some View {
        VStack(alignment: .leading, spacing: 14) {
            switch step {
            case .signIn:
                heading("Sign in to get translations with context", systemImage: "person.crop.circle")
                Text(signInNote)
                SignInButtons { provider in
                    Task { await account.signIn(with: provider); cloudSession = await account.hasCloudSession() }
                }
                .disabled(account.busy)
                if let message = account.message { Text(message).font(.caption).foregroundStyle(.orange) }
                if account.busy { ProgressView() }
            case .turnOn:
                heading("One step is left: turn on contextual translation", systemImage: "text.bubble")
                Text(AppLanguage.text("The selected text and the sentences around it are sent through our server to OpenAI, which writes the translation, the explanation or the answer. You can turn this off in Settings at any time."))
                Button { ContextAnalysisSettings.setCloudAnalysisEnabled(true) } label: {
                    WholeWords(AppLanguage.text("Turn on")).frame(maxWidth: .infinity)
                }
                .nativePrimaryAction()
                .accessibilityIdentifier("translation-help.turn-on")
            case .ready:
                heading("Everything is ready", systemImage: "checkmark.circle.fill")
                Text(AppLanguage.text("Contextual translation is on. Select a word or a phrase while reading and tap Explain or Ask."))
                    .accessibilityIdentifier("translation-help.ready")
            case .usedUp(let limit):
                heading("The requests have run out", systemImage: "gauge.with.dots.needle.100percent")
                Text(AppLanguage.text(limit.userMessage)).accessibilityIdentifier("translation-help.used-up")
                if limit.needsPremium, premium.offered {
                    Button { premiumLimit = .modelRequests } label: {
                        WholeWords(AppLanguage.text("Get Premium")).frame(maxWidth: .infinity)
                    }
                    .nativePrimaryAction()
                    .accessibilityIdentifier("translation-help.premium")
                }
            }
        }
        .padding(.vertical, 6)
    }

    private func heading(_ key: String, systemImage: String) -> some View {
        Label { WholeWords(AppLanguage.text(key)) } icon: { Image(systemName: systemImage).foregroundStyle(Theme.accent) }
            .font(.headline)
            .accessibilityAddTraits(.isHeader)
    }

    private func way(_ title: String, systemImage: String, text: String) -> some View {
        Label {
            VStack(alignment: .leading, spacing: 4) {
                WholeWords(AppLanguage.text(title)).font(.subheadline.weight(.semibold))
                Text(AppLanguage.text(text)).font(.subheadline).foregroundStyle(Theme.textSecondary)
            }
        } icon: { Image(systemName: systemImage).foregroundStyle(Theme.accent) }
    }
}
