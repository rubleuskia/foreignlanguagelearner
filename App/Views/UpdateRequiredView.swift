import SwiftUI

/// Stands in for a screen that needs the backend after it has refused this version of the app.
struct UpdateRequiredView: View {
    private var gate: AppUpdateGate { .shared }
    @Environment(\.openURL) private var openURL

    var body: some View {
        ContentUnavailableView {
            Label(AppLanguage.text("Update the app"), systemImage: "arrow.down.app")
        } description: {
            Text(AppLanguage.text("This version of the app is no longer supported. Update it to use the catalog, translations and Premium. The books on this device stay available."))
                .accessibilityIdentifier("update.message")
        } actions: {
            if let url = gate.storeURL {
                Button(AppLanguage.text("Update")) { openURL(url) }
                    .nativePrimaryAction()
                    .accessibilityIdentifier("update.open-store")
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.background)
    }
}
