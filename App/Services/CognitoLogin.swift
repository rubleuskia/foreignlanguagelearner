import AuthenticationServices
import CryptoKit
import Foundation
import OSLog
import Security
import UIKit

/// A Cognito hosted sign-in that goes straight to one federated identity provider.
struct CognitoLogin: Sendable, Equatable {
    let loginURL: URL
    let clientID: String
    let callbackURL: URL
    let identityProvider: String
    let scope: String

    /// An `application/x-www-form-urlencoded` body for the Cognito OAuth endpoints.
    static func form(_ fields: [String: String]) -> Data {
        Data(fields.sorted(by: { $0.key < $1.key }).map { key, value in
            "\(key.addingPercentEncoding(withAllowedCharacters: .alphanumerics)!)=\(value.addingPercentEncoding(withAllowedCharacters: .alphanumerics)!)"
        }.joined(separator: "&").utf8)
    }
}

/// Why the hosted sign-in did not return an authorization code.
enum CognitoLoginError: Error, LocalizedError, Equatable {
    /// The sign-in provider's own error, shown as is because it names the cause (for example a refused attribute).
    case provider(String)
    case invalidCallback
    var errorDescription: String? {
        switch self {
        case .provider(let detail): AppLanguage.text("Sign-in failed") + (detail.isEmpty ? "." : ": " + detail)
        case .invalidCallback: AppLanguage.text("Sign-in returned an unexpected response. Try again.")
        }
    }
}

struct CognitoPKCE: Sendable {
    private static let logger = Logger(subsystem: "ForeignLanguageLearner", category: "Login")
    let verifier: String
    let state: String
    init() throws {
        func random() throws -> String {
            var bytes = [UInt8](repeating: 0, count: 32)
            guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else { throw AccountSessionError.unavailable }
            return Data(bytes).base64URLEncoded
        }
        verifier = try random(); state = try random()
    }
    var challenge: String { Data(SHA256.hash(data: Data(verifier.utf8))).base64URLEncoded }
    func loginURL(_ login: CognitoLogin) -> URL {
        var parts = URLComponents(url: login.loginURL.appendingPathComponent("oauth2/authorize"), resolvingAgainstBaseURL: false)!
        parts.queryItems = [URLQueryItem(name: "response_type", value: "code"), .init(name: "client_id", value: login.clientID),
            .init(name: "redirect_uri", value: login.callbackURL.absoluteString), .init(name: "state", value: state),
            .init(name: "code_challenge", value: challenge), .init(name: "code_challenge_method", value: "S256"),
            .init(name: "identity_provider", value: login.identityProvider), .init(name: "scope", value: login.scope)]
        return parts.url!
    }
    func code(from callback: URL, login: CognitoLogin) throws -> String {
        let items = URLComponents(url: callback, resolvingAgainstBaseURL: false)?.queryItems ?? []
        // Names and the provider's error only: the code and state are secrets and never logged.
        let error = items.first(where: { $0.name == "error" })?.value
        let description = items.first(where: { $0.name == "error_description" })?.value
        Self.logger.info("""
            Login callback \(callback.scheme ?? "-", privacy: .public)://\(callback.host ?? "-", privacy: .public)\(callback.path, privacy: .public) \
            parameters=\(items.map(\.name).joined(separator: ","), privacy: .public) \
            state_matches=\(items.first(where: { $0.name == "state" })?.value == state, privacy: .public) \
            error=\(error ?? "-", privacy: .public) description=\(description ?? "-", privacy: .public)
            """)
        if let error { throw CognitoLoginError.provider([error, description].compactMap { $0 }.joined(separator: ": ")) }
        // An empty fragment ("...#") is what some providers append to a redirect; it carries nothing.
        let checks: [(String, Bool)] = [
            ("scheme", callback.scheme == login.callbackURL.scheme), ("host", callback.host == login.callbackURL.host),
            ("path", callback.path == login.callbackURL.path), ("fragment", (callback.fragment ?? "").isEmpty),
            ("state", items.filter({ $0.name == "state" }).count == 1 && items.first(where: { $0.name == "state" })?.value == state),
            ("code", items.filter({ $0.name == "code" }).count == 1 && !(items.first(where: { $0.name == "code" })?.value ?? "").isEmpty),
        ]
        if let failed = checks.first(where: { !$0.1 })?.0 {
            Self.logger.error("Login callback rejected: \(failed, privacy: .public) fragment_length=\(callback.fragment?.count ?? -1, privacy: .public)")
            throw CognitoLoginError.invalidCallback
        }
        return items.first(where: { $0.name == "code" })!.value!
    }
}

/// Runs the hosted sign-in in an ephemeral web session and returns the authorization code with its PKCE verifier.
@MainActor
final class CognitoLoginFlow: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var webSession: ASWebAuthenticationSession?
    func signIn(_ login: CognitoLogin) async throws -> (code: String, verifier: String) {
        guard webSession == nil else { throw ContextAnalysisError.busy }
        let pkce = try CognitoPKCE()
        let code = try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<String, Error>) in
            let session = ASWebAuthenticationSession(url: pkce.loginURL(login), callbackURLScheme: login.callbackURL.scheme) { [weak self] url, error in
                Task { @MainActor in
                    self?.webSession = nil
                    guard error == nil, let url else { continuation.resume(throwing: CancellationError()); return }
                    do { continuation.resume(returning: try pkce.code(from: url, login: login)) }
                    catch { continuation.resume(throwing: error) }
                }
            }
            session.presentationContextProvider = self; session.prefersEphemeralWebBrowserSession = true
            webSession = session
            if !session.start() { webSession = nil; continuation.resume(throwing: AccountSessionError.unavailable) }
        }
        return (code, pkce.verifier)
    }
    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first(where: \.isKeyWindow) ?? UIWindow()
    }
}

extension Data {
    var base64URLEncoded: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
    init?(base64URLEncoded value: String) {
        var base64 = value.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        base64 += String(repeating: "=", count: (4 - base64.count % 4) % 4)
        self.init(base64Encoded: base64)
    }
}
