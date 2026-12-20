import SwiftUI
import SwiftData

struct OperatorLibrarySettingsSection: View {
    @State private var flow = CognitoLoginFlow()
    @State private var signedInAs: String?
    @State private var working = false
    @State private var message: String?
    var body: some View {
        Section("Built-in library") {
            if let signedInAs {
                Text(AppLanguage.format("Signed in as %@", signedInAs))
                Button("Sign out", role: .destructive) {
                    working = true
                    Task {
                        defer { working = false; self.signedInAs = nil }
                        do { try await OperatorSession.shared.signOut(); message = nil }
                        catch { message = error.localizedDescription }
                    }
                }
            } else {
                Button("Sign in with Google") {
                    working = true; message = nil
                    Task {
                        defer { working = false }
                        do {
                            let result = try await flow.signIn(OperatorSession.shared.login)
                            try await OperatorSession.shared.signIn(code: result.code, verifier: result.verifier)
                            signedInAs = try await OperatorSession.shared.username()
                        } catch is CancellationError {
                        } catch { message = error.localizedDescription }
                    }
                }
            }
            if working { ProgressView() }
            Text("Sign in with the Google account that has the library operator role. The session renews automatically.")
                .font(.caption).foregroundStyle(.secondary)
            if let message { Text(message).foregroundStyle(.red) }
        }.disabled(working).task {
            do { signedInAs = try await OperatorSession.shared.username() }
            catch { message = error.localizedDescription }
        }
    }
}

struct BuiltinLibraryView: View {
    private struct Archive: Identifiable { let id = UUID(); let url: URL; let book: LibraryBook }
    @Environment(\.modelContext) private var context
    @Query private var items: [LearningItem]
    @State private var service = BuiltinLibraryService()
    @State private var books: [LibraryBook] = []
    @State private var selected: LibraryBook?
    @State private var loading = false
    @State private var error: String?
    @State private var archive: Archive?
    @State private var downloadedURL: URL?
    @State private var openingBook: LearningItem?
    @State private var signedIn = true
    /// The first-run book: listed first and marked as the place to start the tutorial.
    var featuredBookID: String? = nil
    private var ordered: [LibraryBook] {
        books.filter { $0.id == featuredBookID } + books.filter { $0.id != featuredBookID }
    }
    var body: some View {
        List {
            if loading { ProgressView("Loading catalog…") }
            if let error { Text(error).foregroundStyle(.red) }
            if !loading && books.isEmpty { Text("No books available. Check your library sign-in in Settings.") }
            if !loading && !signedIn && !books.isEmpty {
                Text("Free books are available without signing in. Sign in to the library in Settings to see every book.")
                    .font(.caption).foregroundStyle(.secondary).listRowBackground(Color.clear)
            }
            ForEach(ordered) { book in
                HStack(alignment: .top, spacing: 14) {
                    BookCoverImage(bundledName: book.metadata.coverName ?? "cover-books")
                        .frame(width: 76, height: 96).clipShape(RoundedRectangle(cornerRadius: 10))
                    VStack(alignment: .leading, spacing: 8) {
                        if book.id == featuredBookID {
                            Label("Start here: a guided tour of every button", systemImage: "sparkles")
                                .font(.caption.weight(.semibold)).foregroundStyle(Theme.accent)
                                .accessibilityIdentifier("builtin.featured")
                        }
                        Text(book.title).font(Theme.serif(.headline)).foregroundStyle(Theme.textPrimary)
                        if let author = book.metadata.author { Text(author).font(.subheadline).foregroundStyle(.secondary) }
                        Text(metadata(book)).font(.caption).foregroundStyle(.secondary)
                        if let biography = book.metadata.biography {
                            DisclosureGroup("About the author") {
                                Text(biography).font(.caption).foregroundStyle(.secondary)
                                if let url = book.metadata.sourceURL { Link("Source", destination: url).font(.caption) }
                            }.font(.caption)
                        }
                        if let existing = BuiltinLibraryIdentity.existing(bookID: book.id, items: items) {
                            Label("Already in library", systemImage: "checkmark.circle.fill").font(.caption).foregroundStyle(.green)
                            Button("Open book") { openingBook = existing }
                                .buttonStyle(.borderless)
                                .accessibilityIdentifier("builtin.open.\(book.id)")
                        } else if selected?.id == book.id {
                            ProgressView("Downloading and verifying…")
                            Button("Cancel", role: .cancel) { selected = nil }.buttonStyle(.borderless)
                        } else {
                            Button("Download", systemImage: "arrow.down.circle") { selected = book }
                                .buttonStyle(.borderless)
                                .disabled(selected != nil || archive != nil)
                                .accessibilityIdentifier("builtin.download.\(book.id)")
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }.padding(.vertical, 8).listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain).scrollContentBackground(.hidden)
        .background(Theme.background)
        .navigationDestination(item: $openingBook) { BookDetailView(item: $0) }
        .navigationTitle("Built-in library")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { Button("Refresh", systemImage: "arrow.clockwise") { Task { await reload() } }.disabled(loading || selected != nil) }
        .task { await reload() }
        .task(id: selected?.id) {
            guard let book = selected else { return }
            error = nil
            do {
                let url = try await service.download(book)
                guard !Task.isCancelled else { try? FileManager.default.removeItem(at: url); return }
                downloadedURL = url; archive = Archive(url: url, book: book); selected = nil
            } catch is CancellationError { }
            catch {
                if !Task.isCancelled { self.error = error.localizedDescription; selected = nil }
            }
        }
        .sheet(item: $archive, onDismiss: {
            if let downloadedURL { try? FileManager.default.removeItem(at: downloadedURL) }
            downloadedURL = nil
        }) { value in BookImportView(suppliedArchive: value.url, libraryBook: value.book) }
        .onDisappear { selected = nil }
    }
    private func reload() async {
        loading = true; error = nil
        defer { loading = false }
        do {
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--uitesting"),
               ProcessInfo.processInfo.arguments.contains("--builtin-library-fixture") {
                items.first?.builtinLibraryID = "lalka"
                books = [.init(id: "lalka", title: "Lalka", language: "pl", bytes: 600_000_000, sha256: "fixture"),
                         .init(id: "carroll-alicja-w-krainie-czarow", title: "Alicja w Krainie Czarów", language: "pl", bytes: 90_000_000, sha256: "fixture"),
                         .init(id: GuidedTour.bookID, title: "Mały Książę", language: "pl", bytes: 60_000_000, sha256: "fixture")]
                return
            }
            #endif
            (books, signedIn) = try await service.books()
            try await BuiltinLibraryIdentity.reconcile(books: books, items: items, context: context)
        }
        catch { self.error = error.localizedDescription }
    }
    private func metadata(_ book: LibraryBook) -> String {
        var values = [SourceLanguage.name(for: book.language)]
        if let chapters = book.metadata.chapterCount { values.append(AppLanguage.format("%d chapters", chapters)) }
        values.append(ByteCountFormatter.string(fromByteCount: book.bytes, countStyle: .file))
        return values.joined(separator: " · ")
    }
}
