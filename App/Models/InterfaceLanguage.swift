import Foundation

/// The interface languages and the texts in them; `AppLanguage.swift` adds the chosen one.
enum AppLanguage {
    static let key = "interface.language.v1"
    static let supported = ["ru", "en", "pl"]

    /// The interface language until the learner chooses one: the first supported language of the device, else Russian.
    static let deviceDefault = preferred(Locale.preferredLanguages)

    static func preferred(_ deviceLanguages: [String]) -> String {
        deviceLanguages.lazy.compactMap { Locale(identifier: $0).language.languageCode?.identifier }.first(where: supported.contains) ?? "ru"
    }

    static func resolved(_ value: String?, deviceDefault: String = AppLanguage.deviceDefault) -> String {
        guard let value, supported.contains(value) else { return deviceDefault }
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
}
