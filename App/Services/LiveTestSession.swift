#if DEBUG
import Foundation

/// A session of the synthetic test user, issued by `ForeignLanguageLearner.Release live-test ios` and left in the simulator app's
/// temporary directory, so an agent can test model features without a person signing in (docs/LIVE_TESTING.md). Debug builds only.
struct LiveTestSession: Decodable, Equatable {
    let accessToken: String
    let refreshToken: String
    let expiresAt: Date
    enum CodingKeys: String, CodingKey { case accessToken = "access_token", refreshToken = "refresh_token", expiresAt = "expires_at" }

    static let identity = AccountIdentity(provider: .google, subject: "live-test", email: nil, name: "Live test")
    static let file = FileManager.default.temporaryDirectory.appending(path: "live-test-session.json")
    static var requested: Bool { LaunchArguments.contains("--live-test-session") }

    /// Reads the session once: the file with the tokens does not stay in the container.
    static func take(from file: URL = file) throws -> LiveTestSession? {
        guard FileManager.default.fileExists(atPath: file.path) else { return nil }
        let data = try Data(contentsOf: file)
        try FileManager.default.removeItem(at: file)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        return try decoder.decode(LiveTestSession.self, from: data)
    }
}
#endif
