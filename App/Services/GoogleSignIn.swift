import AuthenticationServices
import CryptoKit
import Foundation
import UIKit

/// Google OAuth for an iOS client: authorization code + PKCE in the system browser sheet, no SDK and no client secret.
/// The app keeps only the identity (subject, email, name), never Google tokens.
struct GoogleSignInConfiguration: Sendable, Equatable {
    static let infoKey = "GoogleOAuthClientID"
    static let authorizeURL = URL(string: "https://accounts.google.com/o/oauth2/v2/auth")!
    static let tokenURL = URL(string: "https://oauth2.googleapis.com/token")!
    let clientID: String

    /// `<number>-<suffix>.apps.googleusercontent.com`; the reversed form is Google's redirect scheme for iOS clients.
    init?(clientID raw: String?) {
        let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let suffix = ".apps.googleusercontent.com"
        guard value.hasSuffix(suffix), value.count > suffix.count,
              value.dropLast(suffix.count).allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") }) else { return nil }
        clientID = value
    }
    static var bundled: Self? { Self(clientID: Bundle.main.object(forInfoDictionaryKey: infoKey) as? String) }

    var callbackScheme: String { "com.googleusercontent.apps." + clientID.dropLast(".apps.googleusercontent.com".count) }
    var redirectURI: String { callbackScheme + ":/oauth2redirect" }
}

struct GoogleIdentity: Sendable, Equatable {
    let subject: String
    let email: String?
    let name: String?
}

struct GoogleSignInError: Error, LocalizedError, Equatable {
    let code: String
    var errorDescription: String? {
        AppLanguage.text(code == "NOT_CONFIGURED" ? "Google sign-in is not configured in this build."
            : "Google sign-in failed. Try again.")
    }
}

struct GoogleAuthorizationRequest: Sendable {
    let verifier: String
    let state: String
    let nonce: String

    init() throws {
        func random() throws -> String {
            var bytes = [UInt8](repeating: 0, count: 32)
            guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else { throw GoogleSignInError(code: "RANDOM_UNAVAILABLE") }
            return Data(bytes).base64URLEncoded
        }
        verifier = try random(); state = try random(); nonce = try random()
    }

    func url(_ configuration: GoogleSignInConfiguration) -> URL {
        var parts = URLComponents(url: GoogleSignInConfiguration.authorizeURL, resolvingAgainstBaseURL: false)!
        parts.queryItems = [.init(name: "response_type", value: "code"), .init(name: "client_id", value: configuration.clientID),
            .init(name: "redirect_uri", value: configuration.redirectURI), .init(name: "scope", value: "openid email profile"),
            .init(name: "state", value: state), .init(name: "nonce", value: nonce),
            .init(name: "code_challenge", value: Data(SHA256.hash(data: Data(verifier.utf8))).base64URLEncoded),
            .init(name: "code_challenge_method", value: "S256"),
            // Always show the account chooser, so switching accounts is one tap.
            .init(name: "prompt", value: "select_account")]
        return parts.url!
    }

    func code(from callback: URL, configuration: GoogleSignInConfiguration) throws -> String {
        guard callback.scheme == configuration.callbackScheme,
              let query = URLComponents(url: callback, resolvingAgainstBaseURL: false)?.queryItems,
              query.filter({ $0.name == "state" }).count == 1, query.first(where: { $0.name == "state" })?.value == state,
              !query.contains(where: { $0.name == "error" }), query.filter({ $0.name == "code" }).count == 1,
              let code = query.first(where: { $0.name == "code" })?.value, !code.isEmpty else {
            throw GoogleSignInError(code: "INVALID_CALLBACK")
        }
        return code
    }

    func tokenRequest(code: String, configuration: GoogleSignInConfiguration) -> URLRequest {
        var request = URLRequest(url: GoogleSignInConfiguration.tokenURL)
        request.httpMethod = "POST"; request.timeoutInterval = 20
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = CloudSession.form(["grant_type": "authorization_code", "client_id": configuration.clientID,
            "redirect_uri": configuration.redirectURI, "code": code, "code_verifier": verifier])
        return request
    }

    /// The ID token arrives directly from Google's token endpoint over TLS in exchange for our PKCE verifier,
    /// so the claims are checked without a signature check. A backend using this identity must verify the JWT itself.
    func identity(fromTokenResponse data: Data, configuration: GoogleSignInConfiguration, now: Date = Date()) throws -> GoogleIdentity {
        struct Tokens: Decodable { let id_token: String }
        struct Claims: Decodable {
            let iss: String; let aud: String; let sub: String; let exp: TimeInterval
            let nonce: String?; let email: String?; let email_verified: Bool?; let name: String?
        }
        let invalid = GoogleSignInError(code: "INVALID_TOKEN")
        guard let token = try? JSONDecoder().decode(Tokens.self, from: data).id_token else { throw invalid }
        let segments = token.split(separator: ".", omittingEmptySubsequences: false)
        guard segments.count == 3, let payload = Data(base64URLEncoded: String(segments[1])),
              let claims = try? JSONDecoder().decode(Claims.self, from: payload),
              ["https://accounts.google.com", "accounts.google.com"].contains(claims.iss),
              claims.aud == configuration.clientID, claims.nonce == nonce,
              claims.exp > now.timeIntervalSince1970, !claims.sub.isEmpty else { throw invalid }
        return GoogleIdentity(subject: claims.sub, email: claims.email_verified == false ? nil : claims.email, name: claims.name)
    }
}

@MainActor
final class GoogleSignInFlow: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var webSession: ASWebAuthenticationSession?
    private let client: any ContextAnalysisHTTPClient

    init(client: any ContextAnalysisHTTPClient = URLSessionContextAnalysisHTTPClient(session: URLSession(configuration: .ephemeral))) {
        self.client = client
    }

    func signIn(configuration: GoogleSignInConfiguration) async throws -> GoogleIdentity {
        guard webSession == nil else { throw GoogleSignInError(code: "BUSY") }
        let request = try GoogleAuthorizationRequest()
        let code = try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<String, Error>) in
            let session = ASWebAuthenticationSession(url: request.url(configuration), callbackURLScheme: configuration.callbackScheme) { [weak self] url, error in
                Task { @MainActor in
                    self?.webSession = nil
                    guard error == nil, let url else { continuation.resume(throwing: CancellationError()); return }
                    do { continuation.resume(returning: try request.code(from: url, configuration: configuration)) }
                    catch { continuation.resume(throwing: error) }
                }
            }
            // No shared browser cookie: the next sign-in can pick another Google account.
            session.presentationContextProvider = self; session.prefersEphemeralWebBrowserSession = true
            webSession = session
            if !session.start() { webSession = nil; continuation.resume(throwing: GoogleSignInError(code: "UNAVAILABLE")) }
        }
        let (data, response) = try await client.data(for: request.tokenRequest(code: code, configuration: configuration))
        guard response.statusCode == 200 else { throw GoogleSignInError(code: "TOKEN_EXCHANGE_FAILED") }
        return try request.identity(fromTokenResponse: data, configuration: configuration)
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
