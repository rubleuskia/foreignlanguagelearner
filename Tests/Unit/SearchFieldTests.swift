import SwiftData
import SwiftUI
import XCTest
@testable import ForeignLanguageLearner

/// R3-IOS1-09: the keyboard replaced Polish titles with English words ("lalka " → "Llama ") while they were typed.
@MainActor final class SearchFieldTests: XCTestCase {
    private var window: UIWindow?
    /// Kept to the end of the process: the queries of the screens may outlive them and answer every later save, and one whose store is
    /// closed stops the app (`ProfileSession.releaseScreens`).
    private static var session: ProfileSession?

    override func tearDown() async throws {
        window?.isHidden = true
        window = nil
    }

    private func fields(of view: some View, session: ProfileSession) async throws -> [UITextField] {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        self.window = window
        window.rootViewController = UIHostingController(rootView: NavigationStack { view }
            .modelContainer(session.container)
            .environment(session.translationCoordinator)
            .environment(session.readingVocabulary))
        window.isHidden = false
        for _ in 0..<50 {
            window.layoutIfNeeded()
            let found = textFields(in: window)
            if !found.isEmpty { return found }
            try await Task.sleep(for: .milliseconds(100))
        }
        return []
    }

    private func textFields(in view: UIView) -> [UITextField] {
        (view as? UITextField).map { [$0] } ?? view.subviews.flatMap(textFields)
    }

    func testSearchFieldsDoNotCorrectWhatIsTyped() async throws {
        let session = try ProfileSession(profileID: AccountProfile.guest.id, inMemory: true)
        Self.session = session
        let screens: [(String, AnyView)] = [
            ("library", AnyView(BookLibraryShelf(items: [], recent: nil, resume: { _ in }, delete: { _ in }))),
            ("catalog", AnyView(CatalogView())),
            ("dictionary", AnyView(DictionaryView())),
        ]
        for (name, view) in screens {
            let found = try await fields(of: view, session: session)
            XCTAssertEqual(found.count, 1, name)
            XCTAssertEqual(found.first?.autocorrectionType.rawValue, UITextAutocorrectionType.no.rawValue, name)
        }
    }
}
