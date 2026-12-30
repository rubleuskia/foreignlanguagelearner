import SwiftData
import SwiftUI

/// Book surfaces in the editorial theme: warm page, thin hairlines, accent progress.
enum BookLibraryDesign {
    static let background = Theme.background
    static let surface = Theme.surface
    static let progress = Theme.accent

    static func time(_ value: Double) -> String {
        guard value.isFinite, value > 0, value < Double(Int.max) else { return "0:00" }
        let seconds = Int(value)
        return seconds >= 3600 ? String(format: "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
            : String(format: "%d:%02d", seconds / 60, seconds % 60)
    }
}

@MainActor private enum BookCoverImageCache {
    static let images: NSCache<NSString, UIImage> = {
        let value = NSCache<NSString, UIImage>()
        value.totalCostLimit = 32 * 1_024 * 1_024
        return value
    }()
    static func bundled(_ name: String) -> UIImage? {
        if let cached = images.object(forKey: name as NSString) { return cached }
        guard let path = Bundle.main.path(forResource: name, ofType: "jpg"), let image = UIImage(contentsOfFile: path) else { return nil }
        store(image, key: name)
        return image
    }
    static func store(_ image: UIImage, key: String) {
        images.setObject(image, forKey: key as NSString, cost: Int(image.size.width * image.size.height * image.scale * image.scale * 4))
    }
}

struct BookCoverImage: View {
    var filename = ""
    var bundledName = "cover-books"
    var itemID: UUID? = nil
    var stagedURL: URL? = nil
    var data: Data? = nil
    @State private var image: UIImage?

    private var url: URL? {
        stagedURL ?? (itemID.flatMap { filename.isEmpty ? nil : MediaImportService.directory(for: $0).appending(path: filename) })
    }

    var body: some View {
        GeometryReader { proxy in
            Group {
                if let image { Image(uiImage: image).resizable() }
                else if let fallback = BookCoverImageCache.bundled(bundledName) {
                    Image(uiImage: fallback).resizable()
                } else { Theme.surface.overlay { Image(systemName: "book.closed").font(.largeTitle).foregroundStyle(Theme.textSecondary) } }
            }
            .scaledToFill().frame(width: proxy.size.width, height: proxy.size.height).clipped()
        }
        .task(id: "\(url?.path ?? ""):\(data?.hashValue ?? 0)") {
            let sourceURL = url, sourceData = data
            let key = "\(sourceURL?.path ?? ""):\(sourceData?.hashValue ?? 0)"
            if let cached = BookCoverImageCache.images.object(forKey: key as NSString) { image = cached; return }
            let decoded = await Task.detached(priority: .utility) {
                if let sourceData { return try? BookCoverService.jpeg(sourceData) }
                if let sourceURL { return try? BookCoverService.load(sourceURL) }
                return nil as Data?
            }.value
            guard !Task.isCancelled else { return }
            image = decoded.flatMap(UIImage.init(data:))
            if let image { BookCoverImageCache.store(image, key: key) }
        }
        .accessibilityHidden(true)
    }
}

/// On the cover of a catalog book that came with Premium and stays closed since Premium ended (`CatalogBookLock`).
struct BookLockBadge: View {
    var body: some View {
        Image(systemName: "lock.fill").font(.caption2.weight(.semibold)).foregroundStyle(.white)
            .padding(5).background(.black.opacity(0.6), in: Circle()).padding(4)
            .accessibilityLabel(AppLanguage.text("Needs Premium"))
            // The row is read as one element: the title of the book comes first. No identifier: a button around the cover
            // would take it for its own.
            .accessibilitySortPriority(-1)
    }
}

struct BookProgressBar: View {
    var value: Double
    var color: Color = BookLibraryDesign.progress
    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Capsule().fill(Theme.divider)
                Capsule().fill(color).frame(width: proxy.size.width * (value.isFinite ? min(1, max(0, value)) : 0))
            }
        }
        .frame(height: 3)
        .accessibilityHidden(true)
    }
}

struct BookResumeLabel: View {
    let item: LearningItem
    var body: some View {
        if let track = item.tracks.first(where: { $0.id == item.lastTrackID }) ?? item.tracks.first {
            Text("\(track.title) · \(BookLibraryDesign.time(track.lastPosition))")
        } else if !item.parts.isEmpty {
            Text(AppLanguage.format("Chapter %d · %@", item.partIndex(containing: item.lastPosition) + 1,
                                    BookLibraryDesign.time(item.lastPosition)))
        } else if item.hasAudio || item.isYouTube { Text(BookLibraryDesign.time(item.lastPosition)) }
        else { Text("Saved reading position") }
    }
}

struct BookLibraryShelf: View {
    let items: [LearningItem]
    let recent: LearningItem?
    let resume: (LearningItem) -> Void
    let delete: (IndexSet) -> Void
    @Query private var entries: [DictionaryEntry]

    var body: some View {
        // The search field lives below this boundary, so typing does not regroup the dictionary.
        let phraseCounts = Dictionary(grouping: entries, by: \.sourceItemID).mapValues(\.count)
        BookLibraryShelfContent(items: items, recent: recent, resume: resume, delete: delete, phraseCounts: phraseCounts,
                                deletedPhraseCount: { ids in
                                    // Deleting a book removes the entries that still point at it locally.
                                    entries.count(where: { $0.localSourceItemID.map(ids.contains) ?? false })
                                })
    }
}

private struct BookLibraryShelfContent: View {
    let items: [LearningItem]
    let recent: LearningItem?
    let resume: (LearningItem) -> Void
    let delete: (IndexSet) -> Void
    let phraseCounts: [UUID: Int]
    let deletedPhraseCount: (Set<UUID>) -> Int
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var pendingDeletion: [LearningItem] = []
    @State private var search = ""
    @State private var filter = 0
    @State private var sortByTitle = false
    @State private var selectedBook: LearningItem?
    @State private var resourceUpdate: BookResourceRequest?
    /// Own files come with Premium; the update that was asked for opens after a purchase.
    @State private var updateLimit: LibraryLimit?
    @State private var wantedUpdate: BookResourceRequest?
    @State private var lock = CatalogBookLock.shared
    private var stacks: Bool { typeSize.isAccessibilitySize }

    private var filtered: [LearningItem] {
        let query = SearchQuery(search)
        let values = items.filter { item in
            guard query.matches(item.title) else { return false }
            let completed = item.isBookCompleted || item.readingProgress >= 1
            return filter == 0 || (filter == 1 ? item.isInProgress : completed)
        }
        return sortByTitle ? values.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending } : values
    }

    /// Each capsule is as wide as its title: in equal thirds "Wszystkie książki" took two lines beside the short "W toku".
    /// Where the titles do not fit side by side, and always at accessibility sizes, the capsules are stacked.
    @ViewBuilder private var filters: some View {
        let stack = VStack(spacing: 8) { ForEach(0..<3) { filterButton($0).frame(maxWidth: .infinity) } }
        if stacks { stack } else {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 0) {
                    ForEach(0..<3) { index in
                        // On an iPad the free width would send the last capsule to the far edge.
                        if index > 0 { Spacer(minLength: 4).frame(maxWidth: 48) }
                        filterButton(index).fixedSize()
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                stack
            }
        }
    }

    private func filterButton(_ index: Int) -> some View {
        Button { filter = index } label: {
            Text(AppLanguage.text(["All books", "In progress", "Read"][index])).font(.subheadline.weight(.medium))
                .frame(maxWidth: .infinity).padding(.vertical, 11).padding(.horizontal, 16)
                .contentShape(Capsule())
        }
        .foregroundStyle(filter == index ? Theme.textPrimary : Theme.textSecondary)
        .background(filter == index ? Theme.surface : Color.clear, in: Capsule())
        .overlay(Capsule().stroke(filter == index ? Theme.divider : Color.clear))
        .buttonStyle(.plain).accessibilityAddTraits(filter == index ? .isSelected : [])
    }

    private var shelfHeading: some View {
        // The sort menu keeps its width, so beside it the heading broke by letters ("Все / кни / ги").
        let layout = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout())
        return layout {
            WholeWords(AppLanguage.text("All books")).font(Theme.serif(.title2)).foregroundStyle(Theme.textPrimary)
            if !stacks { Spacer() }
            Menu {
                Button("Recent") { sortByTitle = false }
                Button("Title") { sortByTitle = true }
            } label: {
                // A menu may drop the title of a label at the largest text sizes and keep only its symbol.
                HStack(spacing: 4) {
                    Text(AppLanguage.text(sortByTitle ? "Title" : "Recent"))
                    Image(systemName: "chevron.down").accessibilityHidden(true)
                }.font(.caption).fixedSize()
            }
        }.textCase(nil)
    }

    var body: some View {
        List {
            Section {
                HStack {
                    Image(systemName: "magnifyingglass").foregroundStyle(Theme.textSecondary)
                    TextField("Search library", text: $search)
                        // The keyboard knows the words of the phone's language, not Polish titles: "lalka " became "Llama ".
                        .autocorrectionDisabled()
                        .accessibilityIdentifier("library.search")
                }
                .padding(12)
                .background(Theme.surface, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).stroke(Theme.divider))
                filters.accessibilityElement(children: .contain).accessibilityIdentifier("library.filter")
            }.listRowBackground(Color.clear).listRowSeparator(.hidden)

            if SearchQuery(search).isEmpty, filter != 2, let recent {
                Section { continueReading(recent) }
                    .listRowBackground(Color.clear).listRowSeparator(.hidden)
            }

            Section {
                // A section header stays pinned over the rows. In two lines of large text it covered the cover of a book
                // and took its taps, so there the heading is a row and scrolls away.
                if stacks { shelfHeading.listRowSeparator(.hidden) }
                ForEach(filtered) { item in
                    // At accessibility sizes the cover and the menu leave the text too little width for one word.
                    let rowLayout = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0)) : AnyLayout(HStackLayout(alignment: .top, spacing: 8))
                    let labelLayout = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 14)) : AnyLayout(HStackLayout(alignment: .top, spacing: 14))
                    let statisticsLayout = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 10))
                    rowLayout {
                        NavigationLink { BookDetailView(item: item) } label: {
                            labelLayout {
                                cover(item).frame(width: 64, height: 88).clipShape(RoundedRectangle(cornerRadius: 6))
                                VStack(alignment: .leading, spacing: 8) {
                                    WholeWords(item.title).font(Theme.serif(.title3)).foregroundStyle(Theme.textPrimary)
                                    metadata(item)
                                    progress(item)
                                    statisticsLayout {
                                        if item.hasText { BookVocabularyBadge(item: item) }
                                        WholeWords(AppLanguage.format("Phrases: %d", phraseCounts[item.id, default: 0]))
                                    }.font(.caption2).foregroundStyle(Theme.textSecondary)
                                }.frame(maxWidth: .infinity, alignment: .leading)
                            }.padding(.vertical, 8)
                        }.accessibilityIdentifier("library.book.\(item.id)")
                        if item.isYouTube {
                            YouTubeResourceMenu(item: item).buttonStyle(.borderless)
                        } else if item.isOwnBook {
                            BookResourceMenu(item: item, present: { update(BookResourceRequest(item: item, action: $0)) })
                                .buttonStyle(.borderless)
                        }
                    }
                    // The button of `onDelete` keeps the language the app was opened in. Not `.destructive`: the list would
                    // take the row away before the learner has answered.
                    .swipeActions {
                        Button(AppLanguage.text("Delete"), systemImage: "trash") { pendingDeletion = [item] }.tint(.red)
                    }
                }
                if filtered.isEmpty { Text("No matching books").foregroundStyle(Theme.textSecondary) }
            } header: {
                if !stacks {
                    // The rows scroll under the pinned heading, so it covers them from edge to edge.
                    shelfHeading.scenePadding(.horizontal).padding(.vertical, 8)
                        .background(BookLibraryDesign.background)
                        .listRowInsets(EdgeInsets())
                }
            }
                .listRowBackground(Color.clear).listRowSeparatorTint(Theme.divider)
        }
        .listStyle(.plain).scrollContentBackground(.hidden)
        .background(BookLibraryDesign.background)
        .navigationDestination(item: $selectedBook) { BookDetailView(item: $0) }
        // The wizards keep their state only when the list, not a row, presents them (see BookResourceMenu.present).
        .premiumOfferSheet($updateLimit) { resourceUpdate = wantedUpdate }
        .sheet(item: $resourceUpdate) {
            BookImportView(item: $0.item, action: $0.action).environment(\.openImportedBook) { resourceUpdate = nil; resume($0) }
        }
        // An alert keeps an explicit Cancel button next to the destructive action on iPhone.
        .alert(deletionTitle, isPresented: Binding(
            get: { !pendingDeletion.isEmpty },
            set: { if !$0 { pendingDeletion = [] } }
        ), presenting: pendingDeletion.isEmpty ? nil : pendingDeletion) { books in
            Button("Delete", role: .destructive) {
                let ids = Set(books.map(\.id))
                delete(IndexSet(items.indices.filter { ids.contains(items[$0].id) }))
            }
            .accessibilityIdentifier("library.delete.confirm")
            Button("Cancel", role: .cancel) {}
        } message: { books in
            let count = deletedPhraseCount(Set(books.map(\.id)))
            Text(count > 0
                 ? AppLanguage.format("Dictionary phrases from this book will also be deleted: %d.", count)
                 : AppLanguage.text("This book has no dictionary phrases."))
        }
    }

    private func update(_ request: BookResourceRequest) {
        Task {
            if let stop = await PersonalBookGate.live.knownObstacle() { wantedUpdate = request; updateLimit = stop } else { resourceUpdate = request }
        }
    }

    private var deletionTitle: String {
        pendingDeletion.count == 1
            ? AppLanguage.format("Delete “%@”?", pendingDeletion[0].title)
            : AppLanguage.format("Delete %d books?", pendingDeletion.count)
    }

    /// The book being read is the first thing on the shelf: a serif title, where the
    /// reader stopped, a thin progress line and one accent action.
    private func continueReading(_ recent: LearningItem) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            WholeWords(metadataText(recent)).themeEyebrow()
            let layout = typeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 16))
                : AnyLayout(HStackLayout(alignment: .top, spacing: 16))
            layout {
                VStack(alignment: .leading, spacing: 8) {
                    Button { selectedBook = recent } label: {
                        WholeWords(recent.title).font(Theme.serif(.largeTitle)).foregroundStyle(Theme.textPrimary)
                            .multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
                    }.buttonStyle(.plain)
                    .accessibilityAddTraits(.isHeader)
                }.frame(maxWidth: .infinity, alignment: .leading)
                Button { selectedBook = recent } label: {
                    cover(recent).frame(width: 72, height: 100).clipShape(RoundedRectangle(cornerRadius: 6))
                }.buttonStyle(.plain).accessibilityLabel(recent.title)
                // The label replaces that of the lock on the cover.
                .accessibilityValue(lock.state(of: recent.builtinLibraryID) == .open ? "" : AppLanguage.text("Needs Premium"))
            }
            VStack(alignment: .leading, spacing: 8) {
                BookResumeLabel(item: recent).font(Theme.serif(.body)).foregroundStyle(Theme.readingText)
                progress(recent)
            }
            .padding(.top, 14)
            .themeHairline()
            Button { resume(recent) } label: {
                // Two short lines instead of "Продо…"; the icon would take the width of half a word.
                if stacks { WholeWords(AppLanguage.text("Continue reading")).multilineTextAlignment(.center) }
                else {
                    Label(AppLanguage.text("Continue reading"), systemImage: "book.fill")
                        .lineLimit(1).minimumScaleFactor(0.5)
                        .padding(.horizontal, 8)
                }
            }
            .nativePrimaryAction()
            .accessibilityIdentifier("library.continue")
        }
        .padding(.vertical, 12)
    }

    private func cover(_ item: LearningItem) -> some View {
        BookCoverImage(filename: item.coverFilename, bundledName: item.bundledCoverName, itemID: item.id)
            .overlay(alignment: .topTrailing) { if lock.state(of: item.builtinLibraryID) != .open { BookLockBadge() } }
    }
    private func metadataText(_ item: LearningItem) -> String {
        ([SourceLanguage.name(for: item.sourceLanguageCode)]
            + (item.tracks.isEmpty ? [] : [AppLanguage.format("%d chapters", item.tracks.count)])
            + (item.hasAudio || item.isYouTube ? [BookLibraryDesign.time(item.duration)] : []))
            .joined(separator: " · ")
    }
    private func metadata(_ item: LearningItem) -> some View {
        let layout = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 6))
        return layout {
            if item.isYouTube { Label("YouTube", systemImage: "play.rectangle.fill").foregroundStyle(Theme.Mark.youtube) }
            WholeWords(metadataText(item))
        }.font(.caption).foregroundStyle(Theme.textSecondary)
    }
    private func progress(_ item: LearningItem) -> some View {
        HStack(spacing: 10) {
            BookProgressBar(value: item.readingProgress)
            Text(item.readingProgress, format: .percent.precision(.fractionLength(0)))
                .font(.caption.monospacedDigit()).foregroundStyle(Theme.textSecondary)
        }.accessibilityElement(children: .ignore)
            .accessibilityLabel("Reading progress").accessibilityValue(item.readingProgress.formatted(.percent))
    }
}

struct BookStatisticBar: View {
    let title: String
    let count: Int
    let total: Int
    let color: Color
    var body: some View {
        VStack(spacing: 7) {
            HStack { WholeWords(AppLanguage.text(title)); Spacer(); Text(count, format: .number).monospacedDigit().fixedSize() }
            BookProgressBar(value: total > 0 ? Double(count) / Double(total) : 0, color: color)
        }.font(.subheadline).accessibilityElement(children: .combine)
    }
}

struct BookWordStatistics: View {
    let item: LearningItem
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @Environment(\.dynamicTypeSize) private var typeSize
    @Query private var entries: [DictionaryEntry]
    @State private var readWords: Int?
    @State private var readError = false
    @State private var retry = 0
    private var phrases: Int { entries.filter { $0.sourceItemID == item.id }.count }
    private var phraseTotal: Int {
        entries.filter { SourceLanguage.canonical($0.sourceLanguageCode) == SourceLanguage.canonical(item.sourceLanguageCode) }.count
    }
    private var summary: BookVocabularySummary? { vocabulary.bookSummaries[item.id] }
    private var identity: String {
        "\(item.resourceRevision):\(vocabulary.revision):\(item.isBookCompleted):" + item.tracks.map { "\($0.id):\($0.isCompleted)" }.joined() + item.parts.map { "\($0.id):\($0.isCompleted)" }.joined() + ":\(retry)"
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if let summary, !vocabulary.summariesUpdating {
                if let readWords {
                    let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout())
                    layout {
                        WholeWords(AppLanguage.format("Read words: %d", readWords))
                        if !typeSize.isAccessibilitySize { Spacer() }
                        WholeWords(AppLanguage.format("Unread words: %d", max(0, summary.total - readWords)))
                    }.font(.caption).foregroundStyle(Theme.textSecondary)
                } else if readError { Button("Retry word count") { retry += 1 } }
                else { ProgressView("Counting words…") }
                BookStatisticBar(title: "New words", count: summary.new, total: summary.total, color: Theme.accent)
                // Phrase bars show this book’s share of saved phrases in the same language.
                BookStatisticBar(title: "Saved phrases", count: phrases, total: phraseTotal, color: Theme.textSecondary)
                    .accessibilityHint("Share of saved phrases in this language")
                BookStatisticBar(title: "Studied words", count: summary.total - summary.new, total: summary.total, color: Theme.textPrimary)
                Text(AppLanguage.format("%d unique words", summary.total)).font(.caption).foregroundStyle(Theme.textSecondary)
            } else if vocabulary.bookErrors[item.id] != nil {
                BookVocabularyBadge(item: item)
            } else if item.hasText { ProgressView("Counting words…") }
            else {
                Text("Word statistics require book text.").font(.caption).foregroundStyle(Theme.textSecondary)
                BookStatisticBar(title: "Saved phrases", count: phrases, total: phraseTotal, color: Theme.textSecondary)
                    .accessibilityHint("Share of saved phrases in this language")
            }
        }
        .task(id: identity) {
            readWords = nil; readError = false
            do {
                let scopes: [ReadingScope] = item.isBookCompleted ? [.book] :
                    item.tracks.filter(\.isCompleted).map { .track($0.id) } + item.parts.filter(\.isCompleted).map { .part($0.id) }
                let sources = try scopes.flatMap { try ReadingCompletionService.sources(item: item, scope: $0) }
                let result = try await vocabulary.index.analyze(sources, language: VocabularyTokenizer.groupLanguage(item.sourceLanguageCode))
                try Task.checkCancellation()
                readWords = result.words.count
            } catch is CancellationError { }
            catch { readError = true }
        }
    }
}

struct BookDetailView: View {
    let item: LearningItem
    @Environment(\.modelContext) private var context
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var reading = false
    @State private var unreadFirst = false
    @State private var error: String?

    /// A book nobody has opened starts; "Continue" would promise a place that is not there.
    private var openTitle: String { item.isStarted ? "Continue" : item.hasText ? "Start reading" : "Start listening" }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                ZStack(alignment: .bottomLeading) {
                    BookCoverImage(filename: item.coverFilename, bundledName: item.bundledCoverName, itemID: item.id)
                        .frame(height: 260)
                    LinearGradient(colors: [.clear, Theme.background], startPoint: .center, endPoint: .bottom)
                    Text(item.title).font(Theme.serif(.largeTitle)).foregroundStyle(Theme.textPrimary).padding(20)
                }.frame(height: 260)
                VStack(alignment: .leading, spacing: 24) {
                    // Language, chapters and duration share a line until accessibility sizes, where each gets its own.
                    let metadataLayout = typeSize.isAccessibilitySize
                        ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6)) : AnyLayout(HStackLayout())
                    metadataLayout {
                        if item.isYouTube { Label("YouTube", systemImage: "play.rectangle.fill").foregroundStyle(Theme.Mark.youtube) }
                        Text(SourceLanguage.name(for: item.sourceLanguageCode))
                        if !item.tracks.isEmpty { Text(AppLanguage.format("%d chapters", item.tracks.count)) }
                        if item.hasAudio { Label(BookLibraryDesign.time(item.duration), systemImage: "headphones").fixedSize() }
                        else if item.isYouTube { Label(BookLibraryDesign.time(item.duration), systemImage: "play.rectangle").fixedSize() }
                    }.font(.caption).foregroundStyle(Theme.textSecondary)
                    VStack(spacing: 8) {
                        HStack {
                            WholeWords(AppLanguage.text("Reading progress")); Spacer()
                            Text(item.readingProgress, format: .percent.precision(.fractionLength(0))).fixedSize()
                        }.font(.subheadline)
                        BookProgressBar(value: item.readingProgress)
                    }
                    BookWordStatistics(item: item)
                    CatalogSourceInfoView(item: item)
                    VStack(spacing: 10) {
                        Button { reading = true } label: {
                            Group {
                                // The icon would take the width of half a word.
                                if typeSize.isAccessibilitySize { WholeWords(AppLanguage.text(openTitle)) }
                                else { Label(AppLanguage.text(openTitle), systemImage: "play.fill").lineLimit(1).minimumScaleFactor(0.5) }
                            }.frame(maxWidth: .infinity)
                        }
                            .nativePrimaryAction()
                            .accessibilityIdentifier("book.continue")
                        if item.isStarted { BookResumeLabel(item: item).font(.caption).foregroundStyle(Theme.textSecondary) }
                    }.frame(maxWidth: .infinity)
                    if !item.tracks.isEmpty || !item.parts.isEmpty {
                        let headingLayout = typeSize.isAccessibilitySize
                            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout())
                        headingLayout {
                            WholeWords(AppLanguage.text("Chapters")).font(Theme.serif(.title2))
                            if !typeSize.isAccessibilitySize { Spacer() }
                            Menu {
                                Button("Original order") { unreadFirst = false }
                                Button("Unread first") { unreadFirst = true }
                            } label: { Label(AppLanguage.text(unreadFirst ? "Unread first" : "Original order"), systemImage: "chevron.down").font(.caption) }
                        }
                        LazyVStack(spacing: 0) {
                            ForEach(chapters) { chapter in
                                Button { open(chapter) } label: { chapterRow(chapter) }
                                    .buttonStyle(.plain).accessibilityIdentifier("book.chapter.\(chapter.id)")
                                Divider().overlay(Theme.divider)
                            }
                        }
                    }
                }.padding(.horizontal, 20).padding(.bottom, 24)
            }
        }
        .background(Theme.background)
        .interfaceTitle("About book").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if item.isYouTube {
                ToolbarItem(placement: .topBarTrailing) { YouTubeResourceMenu(item: item) }
            } else if item.isOwnBook {
                ToolbarItem(placement: .topBarTrailing) { BookResourceMenu(item: item, openReader: { reading = true }) }
            }
        }
        .navigationDestination(isPresented: $reading) {
            BookReadingView(item: item)
        }
        .alert("Book", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("OK") { error = nil }
        } message: { Text(error ?? "") }
    }

    private var chapters: [BookChapterPresentation] {
        let values = BookChapterPresentation.chapters(item)
        return unreadFirst ? values.filter { !$0.completed } + values.filter(\.completed) : values
    }

    private func chapterRow(_ chapter: BookChapterPresentation) -> some View {
        let stacks = typeSize.isAccessibilitySize
        let layout = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 14)) : AnyLayout(HStackLayout(spacing: 14))
        let statusLayout = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout())
        return layout {
            BookCoverImage(filename: item.coverFilename, bundledName: item.bundledCoverName, itemID: item.id)
                .frame(width: 66, height: 78).clipShape(RoundedRectangle(cornerRadius: 10))
            VStack(alignment: .leading, spacing: 7) {
                WholeWords(chapter.title).font(.headline).foregroundStyle(Theme.textPrimary).frame(maxWidth: .infinity, alignment: .leading)
                statusLayout {
                    WholeWords(AppLanguage.text(chapter.completed ? "Read" : chapter.position > 0 ? "In progress" : "Not started"))
                    if !stacks { Spacer() }
                    Text("\(BookLibraryDesign.time(chapter.completed ? chapter.duration : chapter.position)) / \(BookLibraryDesign.time(chapter.duration))").monospacedDigit()
                }.font(.caption2).foregroundStyle(Theme.textSecondary)
                BookProgressBar(value: chapter.progress)
            }
            // Under the text a chevron would only add an empty line.
            if chapter.completed || !stacks {
                Image(systemName: chapter.completed ? "checkmark" : "chevron.right")
                    .foregroundStyle(chapter.completed ? Theme.accent : Theme.textSecondary).font(.caption)
                    // A checkmark symbol makes the row "selected" for VoiceOver, which here means the current chapter.
                    .accessibilityHidden(true)
            }
        }
        .padding(.vertical, 14).padding(.horizontal, 10)
        .background(chapter.current ? Theme.accentWash : .clear, in: RoundedRectangle(cornerRadius: 12))
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(chapter.current ? .isSelected : [])
    }

    private func open(_ chapter: BookChapterPresentation) {
        // A closed book keeps its place: the reader shows the Premium page instead of the chapter.
        guard CatalogBookLock.shared.state(of: item.builtinLibraryID) == .open else { reading = true; return }
        let previousTrack = item.lastTrackID, previousPosition = item.lastPosition, previousPlace = item.readingPlace
        if item.tracks.contains(where: { $0.id == chapter.id }) {
            item.lastTrackID = chapter.id
            if let timeline = try? BookTimeline(tracks: item.tracks.map { ($0.id, $0.duration) }) {
                item.lastPosition = (try? timeline.globalTime(trackID: chapter.id, localTime: chapter.position)) ?? previousPosition
            }
        } else if let part = item.parts.first(where: { $0.id.uuidString == chapter.id }) {
            // The place left belongs to the part it was left in.
            if !chapter.current { item.readingPlace = nil }
            item.lastPosition = min(max(part.start, part.lastPosition), max(part.start, part.end - 0.001))
        }
        do { try context.save(); reading = true }
        catch { item.lastTrackID = previousTrack; item.lastPosition = previousPosition; item.readingPlace = previousPlace; self.error = error.interfaceText }
    }
}

struct BookChapterPresentation: Identifiable {
    let id: String
    let title: String
    let duration: Double
    let position: Double
    let completed: Bool
    let current: Bool
    var progress: Double { completed ? 1 : duration > 0 ? min(1, max(0, position / duration)) : 0 }

    @MainActor static func chapters(_ item: LearningItem) -> [Self] {
        if !item.tracks.isEmpty {
            return item.tracks.map {
                .init(id: $0.id, title: $0.title, duration: $0.duration, position: $0.lastPosition,
                      completed: $0.isCompleted, current: $0.id == item.lastTrackID)
            }
        }
        return item.parts.enumerated().map { index, part in
            .init(id: part.id.uuidString, title: AppLanguage.format("Chapter %d", index + 1), duration: part.end - part.start,
                  position: max(0, part.lastPosition - part.start), completed: part.isCompleted,
                  current: index == item.partIndex(containing: item.lastPosition))
        }
    }
}
