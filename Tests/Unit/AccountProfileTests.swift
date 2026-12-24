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
        let account = AccountProfile.account(.google, subject: "123", email: "a@example.com", name: nil)
        XCTAssertEqual(ProfileStorage.url(.store, profile: "guest", roots: roots), roots.applicationSupport.appending(path: "default.store"))
        XCTAssertEqual(ProfileStorage.url(.library, profile: account.id, roots: roots).deletingLastPathComponent().lastPathComponent, account.id)
        XCTAssertNotEqual(ProfileStorage.url(.activity, profile: account.id, roots: roots), ProfileStorage.url(.activity, profile: "guest", roots: roots))
        XCTAssertFalse(account.id.contains("123"))
        XCTAssertEqual(account.id, AccountProfile.account(.google, subject: "123", email: nil, name: nil).id)
        XCTAssertNotEqual(account.id, AccountProfile.account(.google, subject: "124", email: nil, name: nil).id)
        XCTAssertNotEqual(account.id, AccountProfile.account(.apple, subject: "123", email: nil, name: nil).id)
        XCTAssertTrue(AccountProfile.account(.apple, subject: "123", email: nil, name: nil).id.hasPrefix("apple-"))
    }

    func testMovingGuestTransfersOwnedDataDropsDerivedAndKeepsDeviceData() throws {
        let target = AccountProfile.account(.google, subject: "s", email: nil, name: nil).id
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

    func testDeletingAnAccountLeavesTheGuestAndOtherAccounts() throws {
        let account = AccountProfile.account(.google, subject: "s", email: nil, name: nil).id
        let other = AccountProfile.account(.google, subject: "o", email: nil, name: nil).id
        for profile in ["guest", account, other] {
            try write("db", ProfileStorage.url(.store, profile: profile, roots: roots))
            try write("stats", ProfileStorage.url(.activity, profile: profile, roots: roots).appending(path: "statistics-v1.json"))
        }
        try ProfileStorage.delete(account, roots: roots)
        XCTAssertFalse(FileManager.default.fileExists(atPath: roots.applicationSupport(for: account).path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: roots.caches(for: account).path))
        for profile in ["guest", other] {
            XCTAssertTrue(FileManager.default.fileExists(atPath: ProfileStorage.url(.store, profile: profile, roots: roots).path))
            XCTAssertTrue(FileManager.default.fileExists(atPath: ProfileStorage.url(.activity, profile: profile, roots: roots).path))
        }
        XCTAssertNoThrow(try ProfileStorage.delete(account, roots: roots))
    }

    func testGuestIsNeverMergedIntoAnAccountWithData() throws {
        let target = AccountProfile.account(.google, subject: "s", email: nil, name: nil).id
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

    /// Consent given in one account is not consent of the next person who signs in on this device.
    func testConsentToCloudAnalysisBelongsToOneAccount() throws {
        let defaults = UserDefaults(suiteName: "profile-consent-\(UUID().uuidString)")!
        let anna = ProfileStorage.url(.defaults, profile: "google-anna", roots: roots)
        let boris = ProfileStorage.url(.defaults, profile: "google-boris", roots: roots)
        func open(_ target: URL, leaving previous: URL) throws {
            try ProfileDefaults.capture(from: defaults, to: previous)
            try ProfileDefaults.restore(into: defaults, from: target)
        }

        ContextAnalysisSettings.setCloudAnalysisEnabled(true, in: defaults)
        try open(boris, leaving: anna)
        XCTAssertFalse(ContextAnalysisSettings.isCloudAnalysisEnabled(in: defaults))
        try open(anna, leaving: boris)
        XCTAssertTrue(ContextAnalysisSettings.isCloudAnalysisEnabled(in: defaults), "A returning learner is not asked again")

        try open(boris, leaving: anna)
        try ProfileStorage.delete("google-anna", roots: roots)
        try open(anna, leaving: boris)
        XCTAssertFalse(ContextAnalysisSettings.isCloudAnalysisEnabled(in: defaults), "Consent is deleted with the account")
    }
}
