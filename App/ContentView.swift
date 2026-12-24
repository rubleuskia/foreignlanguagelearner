import SwiftUI
import SwiftData
import Translation

struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @Environment(\.modelContext) private var context
    @Environment(DictionaryTranslationCoordinator.self) private var translationCoordinator
    @Query(sort: \LearningItem.createdAt, order: .reverse) private var items: [LearningItem]
    @State private var featuredReader: LearningItem?
    @State private var showingImport = false
    @State private var showingYouTube = false
    @State private var pendingYouTube: YouTubeImport?
    @State private var pendingYouTubeURL: URL?
    @State private var showingBookImport = false
    @State private var showingCloudAlignment = false
    @State private var errorMessage: String?
    @State private var showingFreeLibrary = false

    var body: some View {
        TabView {
            library
                .tabItem { Label("Library", systemImage: "books.vertical") }
            CatalogNavigationView()
                .tabItem { Label("Catalog", systemImage: "square.grid.2x2") }
            // The first release ships without Exams; ExamsNavigationView returns to the tab bar later.
            NavigationStack { DictionaryView() }
                .tabItem { Label("Dictionary", systemImage: "book.closed") }
            NavigationStack { ActivityDashboardView() }
                .tabItem { Label("Activity", systemImage: "chart.bar.xaxis") }
        }
        .tabViewStyle(.sidebarAdaptable)
        .task(id: scenePhase) {
            guard scenePhase == .active else { CatalogModel.shared.suspendAutomaticDownloads(); return }
            repeat {
                await CatalogModel.shared.poll(context: context)
                do { try await Task.sleep(for: .seconds(5)) } catch { return }
            } while !Task.isCancelled
        }
        .onChange(of: scenePhase) { _, phase in if phase == .active { checkYouTubeInbox() } }
        .task { checkYouTubeInbox() }
        .tint(Theme.accent)
        .task {
            do {
                let entries = try context.fetch(FetchDescriptor<DictionaryEntry>())
                try LearningCooldown.backfill(entries, save: { try context.save() })
            } catch { errorMessage = error.localizedDescription }
            seedLearningUXFixtureIfNeeded()
            #if DEBUG
            do { try ActivityUIFixture.seed(context: context) }
            catch { errorMessage = error.localizedDescription }
            do { try ProgressiveBookUIFixture.seed(context: context) }
            catch { errorMessage = error.localizedDescription }
            do { try ReadingVocabularyUIFixture.seed(context: context) }
            catch { errorMessage = error.localizedDescription }
            #endif
            await translationCoordinator.recover(context: context)
            do {
                try LibraryRecoveryService.recover(context: context)
                await vocabulary.start(context: context)
            }
            catch { errorMessage = error.localizedDescription }
        }
        .task(id: vocabularyIndexIdentity) {
            await vocabulary.refreshLibrary(items)
        }
        .translationTask(translationCoordinator.configuration,
                         action: translationCoordinator.perform(session:))
        .alert("Library", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) { Button("OK") { errorMessage = nil } } message: { Text(AppLanguage.text(errorMessage ?? "")) }
    }

    /// At accessibility text sizes the actions follow the heading, so the first one is on screen without scrolling,
    /// and the description comes after them; `ContentUnavailableView` put it first and pushed both buttons off screen.
    @ViewBuilder private var emptyLibrary: some View {
        if typeSize.isAccessibilitySize {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    Label("Your library is empty", systemImage: "books.vertical").font(.title2.bold())
                    emptyLibraryActions
                    emptyLibraryDescription.foregroundStyle(Theme.textSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading).padding(20)
            }
        } else {
            ContentUnavailableView {
                Label("Your library is empty", systemImage: "books.vertical")
            } description: {
                emptyLibraryDescription
            } actions: {
                emptyLibraryActions
            }
        }
    }

    private var emptyLibraryDescription: Text {
        Text("Start with The Little Prince: open the library, download Mały Książę and we will show you every button while you read.")
    }

    @ViewBuilder private var emptyLibraryActions: some View {
        Button("Open the library", systemImage: "books.vertical.fill") { showingFreeLibrary = true }
            .nativePrimaryAction()
            .accessibilityIdentifier("library.start-tutorial")
        Button("Add your own book", systemImage: "plus") { showingBookImport = true }
            .nativeSecondaryAction()
            .accessibilityIdentifier("library.upload")
    }

    private var library: some View {
        NavigationStack {
            Group {
                if items.isEmpty {
                    emptyLibrary
                } else {
                    BookLibraryShelf(items: items, recent: continueReadingItem,
                                     resume: { featuredReader = $0 }, delete: deleteItems)
                }
            }
            .background(Theme.background)
            .safeAreaInset(edge: .top) { ReadingVocabularyStatus() }
            .interfaceTitle("Library")
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    NavigationLink { BuiltinLibraryView() } label: {
                        Label("Built-in library", systemImage: "books.vertical.fill")
                    }
                    .accessibilityIdentifier("library.builtin")
                    LibraryBackupMenu()
                    NavigationLink {
                        ContextualTranslationSettingsView()
                    } label: {
                        Label("Settings", systemImage: "gearshape")
                    }
                    .accessibilityIdentifier("library.settings")

                    Menu {
                        Button("Audio and text", systemImage: "text.line.first.and.arrowtriangle.forward") { showingCloudAlignment = true }
                            .accessibilityIdentifier("library.cloud-alignment")
                        Button("Add book", systemImage: "book") { showingBookImport = true }
                        Button("YouTube video", systemImage: "play.rectangle") { pendingYouTube = nil; pendingYouTubeURL = nil; showingYouTube = true }
                            .accessibilityIdentifier("library.youtube")
                    } label: { Label("Add material", systemImage: "plus") }
                        .accessibilityIdentifier("library.add-menu")
                }
            }
            .navigationDestination(item: $featuredReader) { reader(for: $0) }
            .navigationDestination(isPresented: $showingFreeLibrary) { BuiltinLibraryView(featuredBookID: GuidedTour.bookID) }
            .sheet(isPresented: $showingImport) { ImportItemView() }
            .sheet(isPresented: $showingBookImport) { BookImportView() }
            .sheet(isPresented: $showingCloudAlignment) { CloudAlignmentView() }
            .sheet(isPresented: $showingYouTube) { YouTubeImportView() }
            .sheet(item: $pendingYouTube) { value in YouTubeImportView(incoming: value, inboxURL: pendingYouTubeURL) }
        }
    }

    private func checkYouTubeInbox() {
        guard !showingYouTube, pendingYouTube == nil, !showingBookImport, !showingImport, !showingCloudAlignment else { return }
        do {
            if let (url, payload) = try YouTubeInbox.pending().first {
                pendingYouTubeURL = url; pendingYouTube = payload
            }
        } catch { errorMessage = error.localizedDescription }
    }

    @ViewBuilder private func reader(for item: LearningItem) -> some View {
        if item.tracks.isEmpty { ReaderView(item: item).id(item.resourceRevision) }
        else { BookReaderView(item: item).id(item.resourceRevision) }
    }

    private var continueReadingItem: LearningItem? {
        let unfinished = items.filter { !$0.isBookCompleted }
        if let lastPlayed = unfinished.filter({ $0.lastPlayedAt != nil }).max(by: {
            ($0.lastPlayedAt ?? .distantPast) < ($1.lastPlayedAt ?? .distantPast)
        }) {
            return lastPlayed
        }
        // Existing libraries have no play timestamp until the next explicit Play tap.
        return unfinished.first { $0.lastPosition > 0 || $0.lastTrackID != nil || $0.readingCharacterOffset > 0 }
    }

    private var vocabularyIndexIdentity: String {
        "\(vocabulary.ready):\(vocabulary.revision):" + items.map(ReadingVocabularyStore.catalogKey).joined(separator: ";")
    }

    private func deleteItems(at offsets: IndexSet) {
        var fileTransactions: [LibraryDeleteTransaction] = []
        do {
            for index in offsets {
                let item = items[index]
                let itemID = item.id
                fileTransactions.append(try LibraryFileTransactionService.beginDelete(itemID: itemID))
                for entry in try context.fetch(FetchDescriptor<DictionaryEntry>(predicate: #Predicate { $0.localSourceItemID == itemID })) {
                    translationCoordinator.cancel(entry.id)
                    context.delete(entry)
                }
                context.delete(item)
            }
            try context.save()
            fileTransactions.forEach { LibraryFileTransactionService.complete($0) }
        } catch {
            context.rollback()
            fileTransactions.forEach { LibraryFileTransactionService.rollback($0) }
            errorMessage = error.localizedDescription
        }
    }

    private func summary(for item: LearningItem) -> String {
        if !item.hasAudio { return AppLanguage.text(item.resourceStatus) }
        guard !item.tracks.isEmpty else {
            return item.parts.isEmpty
                ? AppLanguage.format("%d min · %@", Int(item.duration / 60), AppLanguage.text(item.resourceStatus))
                : AppLanguage.format("%d parts · %d transcript segments", item.parts.count, item.segments.count)
        }
        return AppLanguage.format("%d tracks · %d min · %@", item.tracks.count, Int(item.duration / 60), AppLanguage.text(item.resourceStatus))
    }

    private func seedLearningUXFixtureIfNeeded() {
        guard ProcessInfo.processInfo.arguments.contains("--learning-ux-fixture"),
              (try? context.fetchCount(FetchDescriptor<DictionaryEntry>())) == 0 else { return }
        let item = LearningItem(id: UUID(), title: "UI test story", mediaKind: "audio",
                                mediaFilename: "missing.m4a", transcriptFilename: "story.srt",
                                duration: 10, segments: [])
        let practice = DictionaryEntry(
            text: "dzień dobry", item: item, segmentIndex: 0,
            context: SelectionContext(text: "Powiedział dzień dobry.",
                                      selection: NSRange(location: 11, length: 11)),
            audioStart: 1, audioEnd: 2
        )
        practice.translationText = "добрый день"
        if ProcessInfo.processInfo.arguments.contains("--learning-context-fixture") {
            practice.contextTranslationText = "dzień — dzień — день\n\ndobry — dobry — добрый"
            practice.contextSelectedTranslationText = "здравствуйте"
        }
        practice.translationOrigin = .manual
        practice.translationStatus = .ready
        let learnt = DictionaryEntry(text: "do widzenia", item: item, segmentIndex: nil)
        learnt.translationText = "до свидания"
        learnt.translationOrigin = .manual
        learnt.translationStatus = .ready
        learnt.learningLevel = 4
        learnt.levelChangedAt = .now
        learnt.createdAt = Date(timeIntervalSince1970: 1)
        if ProcessInfo.processInfo.arguments.contains("--multilingual-fixture") {
            UserDefaults.standard.set("pl", forKey: SourceLanguage.activeKey)
            let englishBook = LearningItem(id: UUID(), title: "English example", mediaKind: "audio",
                                           mediaFilename: "", transcriptFilename: "", duration: 0, segments: [],
                                           sourceLanguageCode: "en")
            context.insert(englishBook)
            for index in 1...10 {
                let english = DictionaryEntry(text: "English phrase \(index)", item: englishBook, segmentIndex: nil)
                english.translationText = "перевод"; english.translationStatus = .ready
                english.levelChangedAt = .distantPast
                context.insert(english)
            }
        }
        context.insert(item)
        context.insert(practice)
        context.insert(learnt)
        try? context.save()
    }
}
