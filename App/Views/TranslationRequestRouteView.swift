import SwiftUI

struct TranslationRequestRouteView: View {
    let mode: CloudProviderMode
    var body: some View {
        Label {
            Text(AppLanguage.text(mode.routeTitle))
        } icon: { Image(systemName: mode.routeIcon) }
        .font(.caption).foregroundStyle(.secondary)
        .accessibilityIdentifier("translation.request-route")
    }
}
