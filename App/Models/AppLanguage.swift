import Foundation
import Observation
import os

enum AppLanguage {
    static let key = "interface.language.v1"
    static let supported = ["ru", "en", "pl"]

    static func resolved(_ value: String?) -> String {
        guard let value, supported.contains(value) else { return "ru" }
        return value
    }

    /// Read in a view's body, directly or through `text` and `format`, it redraws that view when the language changes.
    static var current: String { effective(InterfaceLanguagePreference.shared.stored) }

    /// The language the interface shows for a stored preference. UI tests run in English unless they ask for Russian.
    static func effective(_ stored: String?) -> String {
        if ProcessInfo.processInfo.arguments.contains("--uitesting"),
           !ProcessInfo.processInfo.arguments.contains("--test-russian-ui") {
            return "en"
        }
        return resolved(stored)
    }

    static func text(_ key: String) -> String { text(key, language: current) }

    static func text(_ key: String, language: String) -> String {
        guard let path = Bundle.main.path(forResource: language, ofType: "lproj"),
              let bundle = Bundle(path: path) else { return key }
        return bundle.localizedString(forKey: key, value: key, table: nil)
    }

    static func format(_ key: String, _ values: CVarArg...) -> String {
        String(format: text(key), locale: Locale(identifier: current), arguments: values)
    }
}

/// The stored interface language as an observable value. UserDefaults reports no change to a view whose body reads it, so
/// a nested row or a picker whose own inputs stayed the same kept the previous language until the next launch.
/// It follows the stored key itself, whoever writes it: the picker in Settings, a restored backup, a test.
private final class InterfaceLanguagePreference: Observable, Sendable {
    static let shared = InterfaceLanguagePreference()
    private let registrar = ObservationRegistrar()
    private let announced: OSAllocatedUnfairLock<String?>

    var stored: String? {
        registrar.access(self, keyPath: \.stored)
        return UserDefaults.standard.string(forKey: AppLanguage.key)
    }

    private init() {
        announced = OSAllocatedUnfairLock(initialState: UserDefaults.standard.string(forKey: AppLanguage.key))
        // Delivered on the main thread, where views redraw. The object lives as long as the app, so nothing unsubscribes.
        NotificationCenter.default.addObserver(forName: UserDefaults.didChangeNotification, object: nil, queue: .main) { [weak self] _ in
            self?.announceChange()
        }
    }

    private func announceChange() {
        let value = UserDefaults.standard.string(forKey: AppLanguage.key)
        let changed = announced.withLock { last in
            defer { last = value }
            return last != value
        }
        if changed { registrar.withMutation(of: self, keyPath: \.stored) {} }
    }
}
