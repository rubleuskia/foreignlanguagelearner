import SwiftUI
import SwiftData

enum CatalogRoute: Hashable {
    case requests
    case genre(String)
    case book(String)
}

/// The catalog, or the request to update an app the backend no longer serves.
struct CatalogTab: View {
    var body: some View {
        if AppUpdateGate.shared.required { UpdateRequiredView() } else { CatalogNavigationView() }
    }
}

struct CatalogNavigationView: View {
    @State private var path = CatalogNavigationView.returning.map { [CatalogRoute.book($0.id)] } ?? []
    @State private var returned = CatalogNavigationView.returning
    @State private var model = CatalogModel.shared
    /// The book the guest signed in for.
    private static var returning: CatalogBook? { CatalogModel.shared.returnsToBook ? CatalogModel.shared.bookToReturnTo : nil }

    var body: some View {
        NavigationStack(path: $path) {
            CatalogView()
                .navigationDestination(for: CatalogRoute.self) { route in
                    switch route {
                    case .requests: CatalogRequestsView()
                    case .genre(let id): CatalogGenreView(id: id)
                    case .book(let id):
                        if let book = model.books.first(where: { $0.id == id }) ?? model.pending[id]?.book ?? (returned?.id == id ? returned : nil) {
                            CatalogDetailView(book: book)
                        } else {
                            ContentUnavailableView("No books found", systemImage: "books.vertical")
                        }
                    }
                }
        }
        .onAppear { if model.returnsToBook { model.bookToReturnTo = nil } }
        .onChange(of: model.bookToOpen, initial: true) { _, book in
            guard let book else { return }
            returned = book; path = [.book(book.id)]
            model.bookToOpen = nil
        }
    }
}

struct CatalogView: View {
    static let shelves: [(String, String)] = [("ready", "Free books"), ("novels", "Novels"),
        ("crime", "Crime"), ("adventure", "Adventure"), ("fairy-tales", "Fairy tales"),
        ("short-stories", "Short stories"), ("poetry", "Poetry"), ("drama", "Drama"), ("essays", "Essays"), ("other", "Other works")]
    @State private var model = CatalogModel.shared
    @State private var search = ""
    @State private var genre: String?
    @Environment(\.modelContext) private var context
    @Query private var items: [LearningItem]
    /// The book of the guided tour is marked and comes first until it is in the library: the empty library sends here for it.
    private var startBookID: String? {
        BuiltinLibraryIdentity.existing(bookID: GuidedTour.bookID, items: items) == nil ? GuidedTour.bookID : nil
    }
    /// A guest's free books stand above the catalog in a grid of their own.
    private var shelves: [(String, String)] { model.hasCatalogAccess ? Self.shelves : Self.shelves.filter { $0.0 != "ready" } }
    private var query: SearchQuery { SearchQuery(search) }
    private var filtered: [CatalogBook] {
        let found = (query.isEmpty ? model.shelfBooks : model.books).filter { book in
            query.matches("\(book.title) \(book.author)") && (genre == nil || book.shelves.contains(genre!))
        }
        return found.filter { $0.id == startBookID } + found.filter { $0.id != startBookID }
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
                if !model.hasCatalogAccess, query.isEmpty {
                    let free = filtered.filter { $0.prepared != nil }
                    VStack(alignment: .leading, spacing: 14) {
                        Text("Free books").font(.title2.bold())
                        Text("Every book here comes with audio and synchronized text, and needs no account.")
                            .font(.subheadline).foregroundStyle(Theme.textSecondary)
                        CatalogGrid(books: free, startBookID: startBookID)
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("catalog.free-shelf")
                    if model.books.contains(where: { $0.prepared == nil }) {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("The whole catalog").font(.title2.bold())
                            Text("The other books of the catalog open with Premium.")
                                .font(.subheadline).foregroundStyle(Theme.textSecondary)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("catalog.premium-hint")
                    }
                }
                if model.books.contains(where: { $0.prepared == nil }) {
                    ScrollView(.horizontal) {
                        HStack {
                            chip("All genres", id: nil)
                            ForEach(shelves, id: \.0) { shelf in chip(shelf.1, id: shelf.0) }
                        }
                    }.scrollIndicators(.hidden)
                }
                if !query.isEmpty {
                    CatalogGrid(books: filtered, startBookID: startBookID)
                } else {
                    ForEach(shelves, id: \.0) { shelf in
                        let books = filtered.filter { $0.shelves.contains(shelf.0) }
                        if !books.isEmpty {
                            VStack(alignment: .leading, spacing: 14) {
                                NavigationLink(value: CatalogRoute.genre(shelf.0)) {
                                    HStack { Text(AppLanguage.text(shelf.1)).font(.title2.bold()); Spacer(); Image(systemName: "chevron.right").font(.body) }
                                }.buttonStyle(.plain)
                                ScrollView(.horizontal) {
                                    LazyHStack(alignment: .top, spacing: 16) {
                                        ForEach(Array(books.prefix(20))) { book in
                                            NavigationLink(value: CatalogRoute.book(book.id)) { CatalogCard(book: book, isStart: book.id == startBookID, onShelf: true).frame(width: 148) }
                                                .buttonStyle(.plain).accessibilityIdentifier("catalog.book.\(book.id)")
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
        .toolbar { Button("Refresh", systemImage: "arrow.clockwise") { Task { await model.reload() } }.disabled(model.loading) }
        .refreshable { await model.reload() }
        .task { await model.reload(force: false) }
        // A free book the learner once imported from its files is the same book: the catalog opens it instead of offering it.
        .task(id: model.books.compactMap(\.prepared?.id)) {
            try? await BuiltinLibraryIdentity.reconcile(books: model.books.compactMap(\.prepared), items: items, context: context)
        }
    }
    private func chip(_ title: String, id: String?) -> some View {
        Button(AppLanguage.text(title)) { genre = id }
            .buttonStyle(.bordered).tint(genre == id ? Theme.accent : Theme.textSecondary)
    }
}

struct CatalogCard: View {
    let book: CatalogBook
    var isStart = false
    /// A shelf takes its height from its first book, so every title there gets two lines.
    var onShelf = false
    @State private var model = CatalogModel.shared
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            CatalogCover(url: book.trustedCoverURL, bundledName: book.prepared?.metadata.coverName)
                .overlay(alignment: .bottomLeading) { // the title stands at the top of every cover
                    if model.marksAccess { CatalogAccessBadge(free: !model.needsPremium(book)).padding(6) }
                }
            if isStart {
                Label("Start here", systemImage: "sparkles").font(.caption.weight(.semibold)).foregroundStyle(Theme.accent)
            }
            Text(book.title).font(.headline).lineLimit(2, reservesSpace: onShelf)
            Text(book.author).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            if !book.duration.isEmpty { Text(book.duration).font(.caption).foregroundStyle(.secondary) }
        }
        // The cover keeps its size when the shelf is a little lower than the card.
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityElement(children: .combine)
    }
}

/// The whole cover, in the proportions all covers of the catalog have.
private struct CatalogCover: View {
    let url: URL?
    /// The cover of a free book until its own arrives, or without a connection.
    let bundledName: String?
    @State private var image: UIImage?

    var body: some View {
        Color.clear.aspectRatio(360 / 509, contentMode: .fit)
            .overlay {
                if let image { Image(uiImage: image).resizable().scaledToFill() }
                else if url == nil || bundledName != nil { BookCoverImage(bundledName: bundledName ?? "cover-books") }
                else { Rectangle().fill(.gray.opacity(0.2)).overlay(Image(systemName: "book.closed")) }
            }
            .clipShape(RoundedRectangle(cornerRadius: 8))
            // Runs again each time the cover comes on screen, so a request that scrolling cancelled is repeated.
            .task(id: url) { if let url, image == nil { image = await CatalogCoverLoader.shared.image(url) } }
            .accessibilityHidden(true)
    }
}

/// Whether the book is free or waits for Premium, on its cover.
private struct CatalogAccessBadge: View {
    let free: Bool
    var body: some View {
        Label(free ? AppLanguage.text("Free") : "Premium", systemImage: free ? "gift.fill" : "lock.fill")
            .font(.caption2.weight(.semibold)).lineLimit(1)
            .foregroundStyle(free ? Theme.onAccent : .white)
            .padding(.horizontal, 8).padding(.vertical, 4)
            .background(free ? AnyShapeStyle(Theme.accent) : AnyShapeStyle(.black.opacity(0.7)), in: Capsule())
            .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            .accessibilitySortPriority(-1)
    }
}

struct CatalogGrid: View {
    let books: [CatalogBook]
    var startBookID: String? = nil
    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 140), alignment: .top)], alignment: .leading, spacing: 24) {
            ForEach(books) { book in
                NavigationLink(value: CatalogRoute.book(book.id)) { CatalogCard(book: book, isStart: book.id == startBookID) }
                    .buttonStyle(.plain).accessibilityIdentifier("catalog.book.\(book.id)")
            }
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
                if !book.genres.isEmpty { Text(book.genres.joined(separator: " · ")).foregroundStyle(.secondary) }
                if !facts.isEmpty { Text(facts) }
                if existing == nil, book.id == GuidedTour.bookID {
                    Label("Start here: a guided tour of every button", systemImage: "sparkles")
                        .font(.subheadline.weight(.semibold)).foregroundStyle(Theme.accent)
                        .accessibilityIdentifier("catalog.featured")
                }
                if let existing {
                    NavigationLink { BookDetailView(item: existing) } label: {
                        actionLabel("Open book", systemImage: "book")
                    }
                    .nativePrimaryAction().accessibilityIdentifier("catalog.open")
                    if let pending = model.pending[book.id], pending.job.status == "succeeded_with_review" {
                        Text("Listen to the result and review uncertain word timings.").font(.footnote)
                    }
                } else if let stage = model.downloads[book.id] {
                    ProgressView(AppLanguage.text(stage == .downloading ? "Downloading and verifying…" : "Adding to library…"))
                        .frame(maxWidth: .infinity)
                    if stage == .downloading {
                        Button("Cancel", role: .cancel) { model.cancelDownload(book.id) }
                            .nativeSecondaryAction().frame(maxWidth: .infinity)
                    }
                } else if let pending = model.pending[book.id] {
                    Text(pending.job.statusText).accessibilityIdentifier("catalog.status")
                    ProgressView(value: Double(pending.job.progress), total: 100)
                    if let remaining = pending.job.remainingText {
                        Text(remaining).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("catalog.remaining")
                    }
                    if let code = pending.job.error_code, !code.isEmpty { Text(CloudAlignmentService.message(for: code, catalog: true)).foregroundStyle(.red) }
                    if pending.job.succeeded {
                        if pending.job.status == "succeeded_with_review" { Text("Listen to the result and review uncertain word timings.").font(.footnote) }
                        Button { download() } label: { actionLabel("Download and import book", systemImage: "arrow.down.circle") }
                            .nativePrimaryAction()
                    } else if pending.job.terminal { startButton }
                } else if book.prepared != nil {
                    Button { download() } label: { actionLabel("Add to library", systemImage: "plus") }
                        .nativePrimaryAction().accessibilityIdentifier("catalog.add")
                } else { startButton }
                if let error = model.downloadErrors[book.id] ?? model.error { Text(error).foregroundStyle(.red) }
                if let biography = book.prepared?.metadata.biography {
                    RowDisclosure(title: AppLanguage.text("About the author")) {
                        Text(biography).foregroundStyle(.secondary)
                        if let url = book.prepared?.metadata.sourceURL { RowLink(title: AppLanguage.text("Source"), url: url) }
                    }.font(.subheadline)
                }
                if book.prepared == nil {
                    Link("Source: Wolne Lektury", destination: book.sourceURL)
                    BookLicenseNote()
                } else if let credits = book.prepared?.metadata.credits { BookCreditsView(credits: credits) }
                if let excerpt = detail?.excerpt, !excerpt.isEmpty {
                    Text("Excerpt").font(.headline)
                    Text(excerpt).font(.body).foregroundStyle(.secondary)
                }
                if let chapters = detail?.chapters {
                    let names = CatalogChapterNames.numbered(CatalogChapterNames.short(chapters, title: book.title, author: book.author))
                    ForEach(Array(names.enumerated()), id: \.offset) { _, name in Text(name).font(.subheadline) }
                }
                let children = model.books.filter { $0.parentID == book.id }
                if !children.isEmpty {
                    Text("Works in this collection").font(.title2.bold())
                    ForEach(children) { child in NavigationLink(value: CatalogRoute.book(child.id)) { Text(child.title) } }
                }
            }.padding()
        }
        .premiumOfferSheet($model.limit) { add() }
        .onChange(of: model.limit) { _, limit in if limit == nil { premiumClosed() } }
        .announcesError(model.downloadErrors[book.id] ?? model.error)
        .background(BookLibraryDesign.background).navigationTitle(book.title).navigationBarTitleDisplayMode(.inline)
        .task(id: book.id) {
            detail = await model.detail(book)
        }
        // Premium may have been bought or have ended elsewhere.
        .task { if book.prepared == nil, model.hasCatalogAccess { await PremiumModel.shared.refresh() } }
    }
    /// A guest may sign in on the Premium page. While the account changes, the page leaves with every other screen and the book is
    /// still needed.
    private func premiumClosed() {
        guard !AccountModel.shared.busy, AccountModel.shared.profile.isGuest || !model.hasCatalogAccess else { return }
        model.bookToReturnTo = nil
        Task { await model.reload(force: false) }
    }
    private var startButton: some View {
        Button(action: add) { actionLabel("Add to library", systemImage: "plus") }
            .nativePrimaryAction().disabled(starting).accessibilityIdentifier("catalog.add")
    }
    private func add() {
        guard existing == nil else { return }
        if model.needsPremium(book) {
            if !model.hasCatalogAccess { model.bookToReturnTo = book }
            model.limit = .catalogBook
            return
        }
        starting = true
        Task { await model.start(book); starting = false }
    }
    /// The one main action of the page: filled and as wide as the page, like "Continue" on the page of a book.
    private func actionLabel(_ title: String, systemImage: String) -> some View {
        Label(AppLanguage.text(title), systemImage: systemImage).frame(maxWidth: .infinity)
    }
    private func download() { Task { _ = await model.download(book, context: context) } }
    /// A prepared book is one file, so its size is known before the download.
    private var facts: String {
        var values: [String] = []
        if book.chapterCount > 0 { values.append(AppLanguage.format("%d chapters", book.chapterCount)) }
        if let bytes = book.prepared?.bytes { values.append(ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)) }
        return values.joined(separator: " · ")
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
