import Foundation

enum AppLanguage {
    static let key = "interface.language.v1"
    static let supported = ["ru", "en", "pl"]

    static func resolved(_ value: String?) -> String {
        guard let value, supported.contains(value) else { return "ru" }
        return value
    }

    static var current: String { effective(UserDefaults.standard.string(forKey: key)) }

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
