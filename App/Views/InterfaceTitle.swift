import SwiftUI

extension View {
    /// A navigation title in the interface language chosen in Settings. A title given as a `LocalizedStringKey` does not
    /// follow the language change: a tab opened before it kept its old title, and the screens pushed over it their old
    /// back-button label, until the next launch. This one is a plain string that observes the language.
    func interfaceTitle(_ key: String) -> some View { modifier(InterfaceTitle(key: key)) }
}

private struct InterfaceTitle: ViewModifier {
    let key: String

    func body(content: Content) -> some View { content.navigationTitle(AppLanguage.text(key)) }
}
