import Foundation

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

    static var current: String { effective(UserDefaults.standard.string(forKey: key)) }

    /// The language the interface shows for a stored preference. UI tests run in English unless they ask for Russian.
    static func effective(_ stored: String?) -> String {
        if LaunchArguments.contains("--uitesting"),
           !LaunchArguments.contains("--test-russian-ui") {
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
