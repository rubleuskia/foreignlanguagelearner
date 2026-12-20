import XCTest
@testable import ForeignLanguageLearner

final class ProfileStorageTests: XCTestCase {
    private var base: URL!
    private var roots: ProfileStorage.Roots!

    override func setUpWithError() throws {
        base = FileManager.default.temporaryDirectory.appending(path: "profiles-\(UUID().uuidString)")
        roots = .init(applicationSupport: base.appending(path: "Support"), caches: base.appending(path: "Caches"))
        try FileManager.default.createDirectory(at: roots.applicationSupport, withIntermediateDirectories: true)
    }
    override func tearDownWithError() throws { try? FileManager.default.removeItem(at: base) }

    private func write(_ text: String, _ url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(text.utf8).write(to: url)
    }

    func testGuestKeepsOriginalLayoutAndAccountsAreIsolated() {
        let account = AccountProfile.google(subject: "123", email: "a@example.com", name: nil)
        XCTAssertEqual(ProfileStorage.url(.store, profile: "guest", roots: roots), roots.applicationSupport.appending(path: "default.store"))
        XCTAssertEqual(ProfileStorage.url(.library, profile: account.id, roots: roots).deletingLastPathComponent().lastPathComponent, account.id)
        XCTAssertNotEqual(ProfileStorage.url(.activity, profile: account.id, roots: roots), ProfileStorage.url(.activity, profile: "guest", roots: roots))
        XCTAssertFalse(account.id.contains("123"))
        XCTAssertEqual(account.id, AccountProfile.google(subject: "123", email: nil, name: nil).id)
        XCTAssertNotEqual(account.id, AccountProfile.google(subject: "124", email: nil, name: nil).id)
    }

    func testMovingGuestTransfersOwnedDataDropsDerivedAndKeepsDeviceData() throws {
        let target = AccountProfile.google(subject: "s", email: nil, name: nil).id
        try write("db", ProfileStorage.url(.store, profile: "guest", roots: roots))
        try write("book", ProfileStorage.url(.library, profile: "guest", roots: roots).appending(path: "B/transcript.txt"))
        try write("defaults", ProfileStorage.url(.defaults, profile: "guest", roots: roots))
        try write("index", ProfileStorage.url(.vocabularyIndex, profile: "guest", roots: roots).appending(path: "index-v1.sqlite"))
        try write("stats", ProfileStorage.url(.activity, profile: "guest", roots: roots).appending(path: "statistics-v1.json"))
        let device = roots.applicationSupport.appending(path: "Diagnostics/context-log.json")
        try write("log", device)
        XCTAssertTrue(ProfileStorage.isEmpty(target, roots: roots))

        try ProfileStorage.moveGuest(to: target, roots: roots)

        XCTAssertTrue(ProfileStorage.isEmpty("guest", roots: roots))
        XCTAssertEqual(try String(contentsOf: ProfileStorage.url(.store, profile: target, roots: roots), encoding: .utf8), "db")
        XCTAssertTrue(FileManager.default.fileExists(atPath: ProfileStorage.url(.library, profile: target, roots: roots).appending(path: "B/transcript.txt").path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: ProfileStorage.url(.vocabularyIndex, profile: "guest", roots: roots).path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: ProfileStorage.url(.vocabularyIndex, profile: target, roots: roots).path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: ProfileStorage.url(.activity, profile: "guest", roots: roots).path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: device.path))
    }

    func testGuestIsNeverMergedIntoAnAccountWithData() throws {
        let target = AccountProfile.google(subject: "s", email: nil, name: nil).id
        try write("guest", ProfileStorage.url(.store, profile: "guest", roots: roots))
        try write("account", ProfileStorage.url(.store, profile: target, roots: roots))
        XCTAssertThrowsError(try ProfileStorage.moveGuest(to: target, roots: roots)) {
            XCTAssertEqual($0 as? ProfileStorageError, .targetNotEmpty)
        }
        XCTAssertEqual(try String(contentsOf: ProfileStorage.url(.store, profile: "guest", roots: roots), encoding: .utf8), "guest")
    }

    func testProfileDefaultsSwapKeepsDeviceSettings() throws {
        let defaults = UserDefaults(suiteName: "profile-defaults-\(UUID().uuidString)")!
        defaults.set("de", forKey: SourceLanguage.activeKey)
        defaults.set(true, forKey: OnboardingPreferences.skippedKey)
        defaults.set(6.0, forKey: "learning.cooldown.level.1")
        defaults.set("en", forKey: AppLanguage.key)
        let guestFile = ProfileStorage.url(.defaults, profile: "guest", roots: roots)
        let accountFile = ProfileStorage.url(.defaults, profile: "google-x", roots: roots)

        try ProfileDefaults.capture(from: defaults, to: guestFile)
        try ProfileDefaults.restore(into: defaults, from: accountFile)
        XCTAssertNil(defaults.string(forKey: SourceLanguage.activeKey))
        XCTAssertFalse(defaults.bool(forKey: OnboardingPreferences.skippedKey))
        XCTAssertEqual(defaults.string(forKey: AppLanguage.key), "en")

        defaults.set("fr", forKey: SourceLanguage.activeKey)
        try ProfileDefaults.capture(from: defaults, to: accountFile)
        try ProfileDefaults.restore(into: defaults, from: guestFile)
        XCTAssertEqual(defaults.string(forKey: SourceLanguage.activeKey), "de")
        XCTAssertEqual(defaults.double(forKey: "learning.cooldown.level.1"), 6)
        XCTAssertTrue(defaults.bool(forKey: OnboardingPreferences.skippedKey))

        try ProfileDefaults.capture(from: defaults, to: guestFile)
        try ProfileDefaults.restore(into: defaults, from: accountFile)
        XCTAssertEqual(defaults.string(forKey: SourceLanguage.activeKey), "fr")
    }
}

final class GoogleSignInTests: XCTestCase {
    private let configuration = GoogleSignInConfiguration(clientID: "123-abc.apps.googleusercontent.com")!

    func testConfigurationDerivesIOSRedirect() {
        XCTAssertEqual(configuration.callbackScheme, "com.googleusercontent.apps.123-abc")
        XCTAssertEqual(configuration.redirectURI, "com.googleusercontent.apps.123-abc:/oauth2redirect")
        XCTAssertNil(GoogleSignInConfiguration(clientID: ""))
        XCTAssertNil(GoogleSignInConfiguration(clientID: "$(GOOGLE_OAUTH_CLIENT_ID)"))
        XCTAssertNil(GoogleSignInConfiguration(clientID: "evil/x.apps.googleusercontent.com"))
    }

    func testAuthorizationURLUsesPKCEAndAccountChooser() throws {
        let request = try GoogleAuthorizationRequest()
        let items = URLComponents(url: request.url(configuration), resolvingAgainstBaseURL: false)!.queryItems!
        let value = { (name: String) in items.first { $0.name == name }?.value }
        XCTAssertEqual(value("code_challenge_method"), "S256")
        XCTAssertEqual(value("prompt"), "select_account")
        XCTAssertEqual(value("state"), request.state)
        XCTAssertEqual(value("nonce"), request.nonce)
        XCTAssertNotEqual(value("code_challenge"), request.verifier)
    }

    func testCallbackRequiresMatchingState() throws {
        let request = try GoogleAuthorizationRequest()
        let good = URL(string: "com.googleusercontent.apps.123-abc:/oauth2redirect?state=\(request.state)&code=C")!
        XCTAssertEqual(try request.code(from: good, configuration: configuration), "C")
        let forged = URL(string: "com.googleusercontent.apps.123-abc:/oauth2redirect?state=other&code=C")!
        XCTAssertThrowsError(try request.code(from: forged, configuration: configuration))
        let denied = URL(string: "com.googleusercontent.apps.123-abc:/oauth2redirect?state=\(request.state)&error=access_denied")!
        XCTAssertThrowsError(try request.code(from: denied, configuration: configuration))
    }

    private func response(_ claims: [String: Any]) throws -> Data {
        let payload = try JSONSerialization.data(withJSONObject: claims).base64URLEncoded
        return try JSONSerialization.data(withJSONObject: ["id_token": "e30.\(payload).sig", "access_token": "a"])
    }

    func testIDTokenClaimsAreValidated() throws {
        let request = try GoogleAuthorizationRequest()
        let now = Date(timeIntervalSince1970: 1_000)
        var claims: [String: Any] = ["iss": "https://accounts.google.com", "aud": configuration.clientID, "sub": "42",
                                     "exp": 2_000, "nonce": request.nonce, "email": "a@example.com", "email_verified": true]
        let identity = try request.identity(fromTokenResponse: response(claims), configuration: configuration, now: now)
        XCTAssertEqual(identity, GoogleIdentity(subject: "42", email: "a@example.com", name: nil))

        for (key, bad) in [("aud", "other" as Any), ("iss", "https://evil.example"), ("nonce", "replayed"), ("exp", 500), ("sub", "")] {
            var broken = claims; broken[key] = bad
            XCTAssertThrowsError(try request.identity(fromTokenResponse: response(broken), configuration: configuration, now: now), key)
        }
        claims["email_verified"] = false
        XCTAssertNil(try request.identity(fromTokenResponse: response(claims), configuration: configuration, now: now).email)
    }
}
