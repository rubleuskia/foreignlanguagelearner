import Foundation

/// The user's consent to send selected text and bounded context to the cloud. Only the user's own answer or
/// switch sets it: neither signing in nor restoring a backup may give consent for them. Each account has its own consent, off at first and deleted with the account
/// (`ProfileDefaults`). The model and prompts are chosen by the server.
enum ContextAnalysisSettings {
    static let cloudAnalysisEnabledKey = "contextAnalysis.cloudEnabled"
    /// The question was answered on this account; it does not open by itself again.
    static let consentAskedKey = "contextAnalysis.consentAsked"

    static func isCloudAnalysisEnabled(in defaults: UserDefaults = .standard) -> Bool {
        defaults.bool(forKey: cloudAnalysisEnabledKey)
    }

    /// Without the consent nothing is sent. The first step that is missing is named: a guest has no switch to turn on yet.
    static func requireCloudAnalysis() async throws {
        guard !isCloudAnalysisEnabled() else { return }
        throw await AccountModel.shared.hasCatalogAccess() ? ContextAnalysisError.missingConfiguration : .unauthorized
    }

    static func setCloudAnalysisEnabled(_ enabled: Bool, in defaults: UserDefaults = .standard) {
        defaults.set(enabled, forKey: cloudAnalysisEnabledKey)
    }

    /// The guest's data became an account's. The account starts without consent, like any other.
    static func forgetGuestConsent(in defaults: UserDefaults) {
        defaults.removeObject(forKey: cloudAnalysisEnabledKey)
        defaults.removeObject(forKey: consentAskedKey)
    }
}
