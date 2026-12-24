import Foundation

/// The user's consent to send selected text and bounded context to the cloud. Only the user's own switch sets it: neither signing in
/// nor restoring a backup may give consent for them. The model and prompts are chosen by the server.
enum ContextAnalysisSettings {
    static let cloudAnalysisEnabledKey = "contextAnalysis.cloudEnabled"

    static func isCloudAnalysisEnabled(in defaults: UserDefaults = .standard) -> Bool {
        defaults.bool(forKey: cloudAnalysisEnabledKey)
    }

    static func setCloudAnalysisEnabled(_ enabled: Bool, in defaults: UserDefaults = .standard) {
        defaults.set(enabled, forKey: cloudAnalysisEnabledKey)
    }
}
