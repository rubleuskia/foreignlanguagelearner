import SwiftUI
import SwiftData

enum CatalogRoute: Hashable {
    case requests
    case genre(String)
    case book(String)
}

struct CatalogNavigationView: View {
    @State private var path: [CatalogRoute] = []
    @State private var model = CatalogModel.shared

    var body: some View {
        NavigationStack(path: $path) {
            CatalogView()
                .navigationDestination(for: CatalogRoute.self) { route in
                    switch route {
                    case .requests: CatalogRequestsView()
                    case .genre(let id): CatalogGenreView(id: id)
                    case .book(let id):
                        if let book = model.books.first(where: { $0.id == id }) ?? model.pending[id]?.book {
                            CatalogDetailView(book: book)
                        } else {
                            ContentUnavailableView("No books found", systemImage: "books.vertical")
                        }
                    }
                }
        }
    }
}

struct CatalogView: View {
    static let shelves: [(String, String)] = [("ready", "Ready to download"), ("novels", "Novels"),
        ("crime", "Crime"), ("adventure", "Adventure"), ("fairy-tales", "Fairy tales"),
        ("short-stories", "Short stories"), ("poetry", "Poetry"), ("drama", "Drama"), ("essays", "Essays"), ("other", "Other works")]
    @State private var model = CatalogModel.shared
    @State private var search = ""
    @State private var genre: String?
    @State private var addingOwnBook = false
    @State private var openingReader: LearningItem?
    private var query: SearchQuery { SearchQuery(search) }
    private var filtered: [CatalogBook] {
        (query.isEmpty ? model.shelfBooks : model.books).filter { book in
            query.matches("\(book.title) \(book.author)") && (genre == nil || book.shelves.contains(genre!))
        }
    }
    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 28) {
                if model.loading { ProgressView("Loading catalog…").frame(maxWidth: .infinity) }
                if let error = model.error { Text(error).foregroundStyle(.red); Button("Retry") { Task { await model.reload() } } }
                if let error = model.legacyError { Text(error).font(.caption).foregroundStyle(.secondary) }
                if !model.pending.isEmpty {
                    NavigationLink(value: CatalogRoute.requests) { Label("Import requests", systemImage: "arrow.down.circle") }
                        .accessibilityIdentifier("catalog.requests")
                }
                if model.hasCatalogAccess {
                    ScrollView(.horizontal) {
                        HStack {
                            chip("All genres", id: nil)
                            ForEach(Self.shelves, id: \.0) { shelf in chip(shelf.1, id: shelf.0) }
                        }
                    }.scrollIndicators(.hidden)
                }
                if !model.hasCatalogAccess {
                    // Guests: the free shelf, no catalog genres or errors.
                    VStack(alignment: .leading, spacing: 14) {
                        Text("Free books").font(.title2.bold())
                        Text("Every book here comes with audio and synchronized text. More free books will appear in this list; your own books are always welcome.")
                            .font(.subheadline).foregroundStyle(Theme.textSecondary)
                        CatalogGrid(books: filtered)
                        Text("Sign in to your account in Settings to open the whole catalog: 3 books are free.")
                            .font(.subheadline).foregroundStyle(Theme.textSecondary)
                            .accessibilityIdentifier("catalog.sign-in-hint")
                        Button("Add your own book", systemImage: "plus") { addingOwnBook = true }
                            .nativeSecondaryAction()
                            .accessibilityIdentifier("catalog.add-own-book")
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("catalog.free-shelf")
                } else if !query.isEmpty {
                    CatalogGrid(books: filtered)
                } else {
                    ForEach(Self.shelves, id: \.0) { shelf in
                        let books = filtered.filter { $0.shelves.contains(shelf.0) }
                        if !books.isEmpty {
                            VStack(alignment: .leading, spacing: 14) {
                                NavigationLink(value: CatalogRoute.genre(shelf.0)) {
                                    HStack { Text(AppLanguage.text(shelf.1)).font(.title2.bold()); Spacer(); Image(systemName: "chevron.right").font(.body) }
                                }.buttonStyle(.plain)
                                ScrollView(.horizontal) {
                                    LazyHStack(alignment: .top, spacing: 16) {
                                        ForEach(Array(books.prefix(20))) { book in
                                            NavigationLink(value: CatalogRoute.book(book.id)) { CatalogCard(book: book).frame(width: 148) }.buttonStyle(.plain)
                                        }
                                    }
                                }.scrollIndicators(.hidden)
                            }
                        }
                    }
                }
                if model.foundNothing(in: filtered) {
                    ContentUnavailableView("No books found", systemImage: "books.vertical",
                        description: Text("Try another search."))
                }
            }.padding()
        }
        .background(Theme.background)
        .interfaceTitle("Catalog")
        .searchable(text: $search, prompt: "Search by title or author")
        .autocorrectionDisabled()
        .sheet(isPresented: $addingOwnBook) {
            BookImportView().environment(\.openImportedBook) { addingOwnBook = false; openingReader = $0 }
        }
        .navigationDestination(item: $openingReader) { BookReadingView(item: $0) }
        .toolbar { Button("Refresh", systemImage: "arrow.clockwise") { Task { await model.reload() } }.disabled(model.loading) }
        .refreshable { await model.reload() }
        .task { await model.reload(force: false) }
    }
    private func chip(_ title: String, id: String?) -> some View {
        Button(AppLanguage.text(title)) { genre = id }
            .buttonStyle(.bordered).tint(genre == id ? Theme.accent : Theme.textSecondary)
    }
}

struct CatalogCard: View {
    let book: CatalogBook
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Group {
                if let url = book.coverURL, url.scheme == "https", url.host == "wolnelektury.pl" {
                    AsyncImage(url: url) { image in image.resizable().scaledToFill() } placeholder: { placeholder }
                } else { BookCoverImage(bundledName: book.prepared?.metadata.coverName ?? "cover-books") }
            }.frame(height: 188).frame(maxWidth: .infinity).clipped().clipShape(RoundedRectangle(cornerRadius: 8))
            Text(book.title).font(.headline).lineLimit(2)
            Text(book.author).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            if !book.duration.isEmpty { Text(book.duration).font(.caption).foregroundStyle(.secondary) }
        }.accessibilityElement(children: .combine)
    }
    private var placeholder: some View { Rectangle().fill(.gray.opacity(0.2)).overlay(Image(systemName: "book.closed")) }
}

struct CatalogGrid: View {
    let books: [CatalogBook]
    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 140), alignment: .top)], alignment: .leading, spacing: 24) {
            ForEach(books) { book in NavigationLink(value: CatalogRoute.book(book.id)) { CatalogCard(book: book) }.buttonStyle(.plain) }
        }
    }
}

private struct CatalogGenreView: View {
    let id: String
    @State private var model = CatalogModel.shared
    private var title: String { CatalogView.shelves.first { $0.0 == id }?.1 ?? "Catalog" }
    private var books: [CatalogBook] { model.shelfBooks.filter { $0.shelves.contains(id) } }
    var body: some View { ScrollView { CatalogGrid(books: books).padding() }.navigationTitle(AppLanguage.text(title)).background(BookLibraryDesign.background) }
}

struct CatalogDetailView: View {
    let book: CatalogBook
    @Environment(\.modelContext) private var context
    @Query private var items: [LearningItem]
    @State private var model = CatalogModel.shared
    @State private var detail: CatalogBook?
    @State private var starting = false
    private var existing: LearningItem? { BuiltinLibraryIdentity.existing(bookID: book.id, items: items) }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                CatalogCard(book: book).frame(width: 210).frame(maxWidth: .infinity)
                if let parent = book.parentTitle { Text(AppLanguage.format("Part of: %@", parent)).foregroundStyle(.secondary) }
                Text(book.genres.joined(separator: " · ")).foregroundStyle(.secondary)
                Text(AppLanguage.format("%d chapters", book.chapterCount))
                if let existing {
                    NavigationLink { BookDetailView(item: existing) } label: { Label("Open book", systemImage: "book") }
                    if let pending = model.pending[book.id], pending.job.status == "succeeded_with_review" {
                        Text("Listen to the result and review uncertain word timings.").font(.footnote)
                    }
                } else if model.downloads[book.id] != nil {
                    ProgressView("Downloading and verifying…")
                } else if let pending = model.pending[book.id] {
                    Text(pending.job.statusText).accessibilityIdentifier("catalog.status")
                    ProgressView(value: Double(pending.job.progress), total: 100)
                    if let remaining = pending.job.remainingText {
                        Text(remaining).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("catalog.remaining")
                    }
                    if let code = pending.job.error_code, !code.isEmpty { Text(CloudAlignmentService.message(for: code, catalog: true)).foregroundStyle(.red) }
                    if pending.job.succeeded {
                        if pending.job.status == "succeeded_with_review" { Text("Listen to the result and review uncertain word timings.").font(.footnote) }
                        Button("Download and import book") { Task { await model.download(book, context: context) } }.buttonStyle(.borderedProminent)
                    } else if pending.job.terminal { startButton }
                } else if book.prepared != nil {
                    Button("Add to library") { Task { await model.download(book, context: context) } }.buttonStyle(.borderedProminent)
                } else { startButton }
                if let error = model.downloadErrors[book.id] ?? model.error { Text(error).foregroundStyle(.red) }
                if book.prepared == nil {
                    Link("Source: Wolne Lektury", destination: book.sourceURL)
                    BookLicenseNote()
                } else if let credits = book.prepared?.metadata.credits { BookCreditsView(credits: credits) }
                if let excerpt = detail?.excerpt, !excerpt.isEmpty {
                    Text("Excerpt").font(.headline)
                    Text(excerpt).font(.body).foregroundStyle(.secondary)
                }
                if let chapters = detail?.chapters {
                    ForEach(Array(chapters.enumerated()), id: \.offset) { index, name in Text("\(index + 1). \(name)").font(.subheadline) }
                }
                let children = model.books.filter { $0.parentID == book.id }
                if !children.isEmpty {
                    Text("Works in this collection").font(.title2.bold())
                    ForEach(children) { child in NavigationLink(value: CatalogRoute.book(child.id)) { Text(child.title) } }
                }
            }.padding()
        }
        .libraryLimitSheet($model.limit)
        .announcesError(model.downloadErrors[book.id] ?? model.error)
        .background(BookLibraryDesign.background).navigationTitle(book.title).navigationBarTitleDisplayMode(.inline)
        .task(id: book.id) {
            if book.chapters != nil { detail = book }
            else if book.prepared == nil { detail = try? await CloudAlignmentService().catalogDetail(book.id) }
        }
    }
    private var startButton: some View {
        Button("Add to library") { starting = true; Task { await model.start(book); starting = false } }
            .buttonStyle(.borderedProminent).disabled(starting)
    }
}

private struct CatalogRequestsView: View {
    @State private var model = CatalogModel.shared
    var body: some View {
        List(Array(model.pending.values).sorted { $0.book.title < $1.book.title }, id: \.book.id) { value in
            NavigationLink(value: CatalogRoute.book(value.book.id)) {
                VStack(alignment: .leading) { Text(value.book.title); Text(value.job.statusLine).font(.caption).foregroundStyle(.secondary) }
            }.accessibilityIdentifier("catalog.request.\(value.book.id)")
        }.interfaceTitle("Import requests")
    }
}

struct CatalogSourceInfoView: View {
    struct Info: Decodable, Sendable {
        struct Narration: Decodable, Sendable { let artist: String; let director: String }
        let provider: String
        let url: URL
        let originalNotices: String?
        let narration: [Narration]
    }
    let item: LearningItem
    @State private var info: Info?
    var body: some View {
        if let info {
            DisclosureGroup("Source and license") {
                VStack(alignment: .leading, spacing: 12) {
                    Text(info.provider).font(.headline)
                    if info.url.scheme == "https", info.url.host == "wolnelektury.pl" { Link("Source: Wolne Lektury", destination: info.url) }
                    Text(Set(info.narration.map(\.artist).filter { !$0.isEmpty }).sorted().joined(separator: ", "))
                    Text(Set(info.narration.map(\.director).filter { !$0.isEmpty }).sorted().joined(separator: ", "))
                    if let notices = info.originalNotices { Text(notices).font(.caption).textSelection(.enabled) }
                    BookLicenseNote()
                }.font(.subheadline)
            }
            .task(id: item.resourceRevision) { await load() }
        } else if let credits = item.builtinLibraryID.flatMap({ LibraryBookMetadata.bundled[$0]?.credits }) {
            // The prepared packages carry no provenance.json.
            DisclosureGroup("Source and license") { BookCreditsView(credits: credits).frame(maxWidth: .infinity, alignment: .leading) }
                .task(id: item.resourceRevision) { await load() }
        } else { Color.clear.frame(height: 0).task(id: item.resourceRevision) { await load() } }
    }
    private func load() async {
        let url = MediaImportService.directory(for: item.id).appending(path: "provenance.json")
        info = await Task.detached(priority: .utility) {
            guard let bytes = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, bytes <= 2_000_000,
                  let data = try? Data(contentsOf: url) else { return nil as Info? }
            return try? JSONDecoder().decode(Info.self, from: data)
        }.value
    }
}
