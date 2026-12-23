import SwiftUI

/// Free book places of the signed-in account and what Premium adds. Purchases are not on sale yet, so the screen says
/// so instead of showing a price.
struct PremiumView: View {
    /// `AppLanguage.text` reads UserDefaults, which SwiftUI does not track: observing the key re-renders on a language change.
    @AppStorage(AppLanguage.key) private var interfaceLanguage = "ru"
    /// Set when the learner was stopped while adding a book.
    var limit: LibraryLimit? = nil
    @State private var account = AccountModel.shared
    @State private var allowance: LibraryAllowance?
    @State private var error: String?

    var body: some View {
        Form { Group {
            if let limit {
                Section { Text(limit.localizedDescription).accessibilityIdentifier("premium.limit") }
            }
            if account.profile.isGuest { AccountSection() }
            if let allowance {
                Section {
                    if allowance.premium {
                        Label(AppLanguage.text("Premium is active"), systemImage: "checkmark.seal")
                    } else {
                        row("Catalog books", allowance.catalogBooks)
                        row("Own books", allowance.personalBooks)
                    }
                } header: { Text(AppLanguage.text("Free books used")) }
            }
            if let error { Text(error).font(.caption).foregroundStyle(.orange) }
            Section {
                Text(AppLanguage.text("3 catalog books and 3 own books, for all time. Books you delete still count."))
                Text(AppLanguage.text("Own books with audio and text are synchronized for you."))
                Text(AppLanguage.text("The reader, dictionary, practice, YouTube videos and on-device translation have no limits."))
            } header: { Text(AppLanguage.text("Free")) }
            Section {
                Text(AppLanguage.text("The whole catalog, any number of own books and 20 hours of audio synchronization a month."))
            } header: { Text("Premium") } footer: {
                Text(AppLanguage.text("Premium is not on sale yet. Books already in your library stay available."))
            }
        }.themeRows() }
        .nativeForm()
        .navigationTitle("Premium")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: account.profile.id) { await load() }
    }

    private func row(_ title: String, _ shelf: LibraryAllowance.Shelf) -> some View {
        LabeledContent(AppLanguage.text(title), value: AppLanguage.format("%d of %d", shelf.used, shelf.limit))
    }

    private func load() async {
        allowance = nil; error = nil
        guard await account.hasCatalogAccess() else { return }
        do { allowance = try await CloudAlignmentService().libraryAllowance() }
        catch where error.isCancellation { }
        catch { self.error = error.localizedDescription }
    }
}

extension View {
    /// Shows the limits screen when adding a book was refused.
    func libraryLimitSheet(_ limit: Binding<LibraryLimit?>) -> some View {
        sheet(item: limit) { value in
            NavigationStack {
                PremiumView(limit: value)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button(AppLanguage.text("Done")) { limit.wrappedValue = nil }.accessibilityIdentifier("premium.done")
                        }
                    }
            }
        }
    }
}
