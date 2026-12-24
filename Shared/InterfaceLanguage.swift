import Foundation

/// The interface languages and the texts in them, for the app and for its share extension.
enum AppLanguage {
    static let key = "interface.language.v1"
    static let supported = ["ru", "en", "pl"]

    static func resolved(_ value: String?) -> String {
        guard let value, supported.contains(value) else { return "ru" }
        return value
    }

    static func text(_ key: String, language: String) -> String {
        guard let path = Bundle.main.path(forResource: language, ofType: "lproj"),
              let bundle = Bundle(path: path) else { return key }
        return bundle.localizedString(forKey: key, value: key, table: nil)
    }

    static func format(_ key: String, language: String, _ values: CVarArg...) -> String {
        format(key, language: language, arguments: values)
    }

    static func format(_ key: String, language: String, arguments: [CVarArg]) -> String {
        String(format: text(key, language: language), locale: Locale(identifier: language), arguments: arguments)
    }

    /// The language chosen in the app. The share extension is another process and cannot read the app's own settings,
    /// so the app keeps a copy in the storage they share.
    static var sharedWithExtension: String? {
        get { UserDefaults(suiteName: YouTubeInbox.group)?.string(forKey: key) }
        set { UserDefaults(suiteName: YouTubeInbox.group)?.set(newValue, forKey: key) }
    }
}
