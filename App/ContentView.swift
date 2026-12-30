import SwiftUI
import SwiftData
import Translation

struct ContentView: View {
    private enum AppTab { case library, catalog, dictionary, activity, settings }
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @Environment(\.modelContext) private var context
    @Environment(DictionaryTranslationCoordinator.self) private var translationCoordinator
    @Query(sort: \LearningItem.createdAt, order: .reverse) private var items: [LearningItem]
    @State private var featuredReader: LearningItem?
    @State private var showingBookImport = false
    @State private var importLimit: LibraryLimit?
    @State private var importPurpose = PersonalBookGate.Purpose.book
    @State private var showingCloudAlignment = false
    @Environment(\.horizontalSizeClass) private var sizeClass
    @State private var errorMessage: String?
    /// The guest who signed in on the page of a book comes back to that page: the change of account rebuilds this view.
    @State private var tab = CatalogModel.shared.returnsToBook ? AppTab.catalog : .library

    var body: some View {
        TabView(selection: $tab) {
            library
                .tabItem { Label("Library", systemImage: "books.vertical") }
                .tag(AppTab.library)
            CatalogNavigationView()
                .tabItem { Label("Catalog", systemImage: "square.grid.2x2") }
                .tag(AppTab.catalog)
            // The first release ships without Exams; ExamsNavigationView returns to the tab bar later.
            NavigationStack { DictionaryView() }
                .tabItem { Label("Dictionary", systemImage: "book.closed") }
                .tag(AppTab.dictionary)
            NavigationStack { ActivityDashboardView() }
                .tabItem { Label("Activity", systemImage: "chart.bar.xaxis") }
                .tag(AppTab.activity)
            NavigationStack { ContextualTranslationSettingsView() }
                .tabItem {
                    // Five names do not fit into the top row of an iPad in portrait: "Настройки" went behind an arrow.
                    if sizeClass == .regular, UIDevice.current.userInterfaceIdiom == .pad { Image(systemName: "gearshape").accessibilityLabel(Text("Settings")) }
                    else { Label("Settings", systemImage: "gearshape") }
                }
                .tag(AppTab.settings)
        }
        // No sidebar on the iPad: its width is fixed and broke the names of the tabs by letters at large text sizes, and its
        // button took the room of "Активность" in the bar.
        .tabViewStyle(.tabBarOnly)
        .task(id: scenePhase) {
            guard scenePhase == .active else { CatalogModel.shared.suspendAutomaticDownloads(); return }
            repeat {
                await CatalogModel.shared.poll(context: context)
                do { try await Task.sleep(for: .seconds(5)) } catch { return }
            } while !Task.isCancelled
        }
        // An account whose Premium has ended learns of it here, and its catalog books close (`CatalogBookLock`).
        .task(id: scenePhase) { if scenePhase == .active { await CatalogBookLock.shared.appBecameActive() } }
        .tint(Theme.accent)
        // Own files turned out to be a catalog book: the page of that book opens in the catalog.
        .onChange(of: CatalogModel.shared.bookToOpen) { _, book in
            guard book != nil else { return }
            showingBookImport = false; showingCloudAlignment = false; tab = .catalog
        }
        .task {
            do {
                let entries = try context.fetch(FetchDescriptor<DictionaryEntry>())
                try LearningCooldown.backfill(entries, save: { try context.save() })
            } catch { errorMessage = error.interfaceText }
            #if DEBUG
            seedLearningUXFixtureIfNeeded()
            do { try ActivityUIFixture.seed(context: context) }
            catch { errorMessage = error.interfaceText }
            do { try ProgressiveBookUIFixture.seed(context: context) }
            catch { errorMessage = error.interfaceText }
            do { try ReadingVocabularyUIFixture.seed(context: context) }
            catch { errorMessage = error.interfaceText }
            do { try BuiltinLibraryUIFixture.seed(context: context) }
            catch { errorMessage = error.interfaceText }
            do { try PremiumUIFixture.seed(context: context) }
            catch { errorMessage = error.interfaceText }
            #endif
            await translationCoordinator.recover(context: context)
            // The account changed while the device answered: the store of this library is closed.
            guard !Task.isCancelled else { return }
            do {
                try LibraryRecoveryService.recover(context: context)
                await vocabulary.start(context: context)
            }
            catch { errorMessage = error.interfaceText }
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
        Text("Start with Alice in Wonderland: open the catalog, add Alicja w Krainie Czarów and we will show you every button while you read.")
    }

    @ViewBuilder private var emptyLibraryActions: some View {
        Button("Open the catalog", systemImage: "square.grid.2x2") { tab = .catalog }
            .nativePrimaryAction()
            .accessibilityIdentifier("library.start-tutorial")
        Button("Add your own book", systemImage: "plus") { addOwn(.book) }
            .nativeSecondaryAction()
            .accessibilityIdentifier("library.upload")
    }

    private var library: some View {
        NavigationStack {
            Group {
                if items.isEmpty {
                    emptyLibrary
                } else {
                    BookLibraryShelf(items: items, recent: LearningItem.continueReading(in: items),
                                     resume: { featuredReader = $0 }, delete: deleteItems)
                }
            }
            .background(Theme.background)
            .safeAreaInset(edge: .top) { ReadingVocabularyStatus() }
            .interfaceTitle("Library")
            .toolbar { ToolbarItem(placement: .topBarTrailing) { addMenu } }
            .navigationDestination(item: $featuredReader) { BookReadingView(item: $0) }
            .premiumOfferSheet($importLimit) { showImport(importPurpose) }
            .sheet(isPresented: $showingBookImport) {
                BookImportView().environment(\.openImportedBook) { showingBookImport = false; featuredReader = $0 }
            }
            .sheet(isPresented: $showingCloudAlignment) {
                CloudAlignmentView().environment(\.openImportedBook) { showingCloudAlignment = false; featuredReader = $0 }
            }
        }
    }

    /// Own books come with Premium: without it its page opens in place of the import, and after a purchase the import opens.
    private func addOwn(_ purpose: PersonalBookGate.Purpose) {
        Task {
            // The status of a book already sent stays reachable after Premium has ended.
            let sent = purpose == .synchronization && CloudAlignmentModel.current.hasRequests
            if !sent, let limit = await PersonalBookGate.live.knownObstacle(purpose) { importPurpose = purpose; importLimit = limit }
            else { showImport(purpose) }
        }
    }

    private func showImport(_ purpose: PersonalBookGate.Purpose) {
        if purpose == .book { showingBookImport = true } else { showingCloudAlignment = true }
    }

    private var addMenu: some View {
        Menu {
            Button("Audio and text", systemImage: "text.line.first.and.arrowtriangle.forward") { addOwn(.synchronization) }
                .accessibilityIdentifier("library.cloud-alignment")
            Button("Add book", systemImage: "book") { addOwn(.book) }
        } label: { ToolbarIcon("Add material", systemImage: "plus") }
            // UI tests wait for the work of the launch by this name (`waitForLibraryStartup`).
            .accessibilityIdentifier(vocabulary.ready ? "library.add-menu" : "library.add-menu.starting")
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
            errorMessage = error.interfaceText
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

    #if DEBUG
    private func seedLearningUXFixtureIfNeeded() {
        guard LaunchArguments.contains("--learning-ux-fixture"),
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
        if LaunchArguments.contains("--learning-context-fixture") {
            practice.contextTranslationText = "dzień — dzień — день\n\ndobry — dobry — добрый"
            practice.contextSelectedTranslationText = "здравствуйте"
        }
        if LaunchArguments.contains("--long-context-fixture") {
            let before = "W słoneczny poranek stary listonosz szedł powoli przez cały park i długo patrzył na wysokie drzewa."
            let sentence = "Przy bramie spotkał sąsiadkę, zdjął czapkę, powiedział jej dzień dobry"
                + " i zapytał, czy nie wie, gdzie mieszka nowy nauczyciel muzyki, bo ma dla niego duży list z Krakowa."
            practice.contextText = "\(before) \(sentence)"
            practice.contextSelectionLocation = ("\(before) \(sentence)" as NSString).range(of: practice.text).location
        }
        practice.translationOrigin = .manual
        practice.translationStatus = .ready
        if LaunchArguments.contains("--unsupported-pair-fixture") {
            practice.translationText = nil; practice.translationOrigin = nil; practice.translationStatus = .unsupported
        }
        let learnt = DictionaryEntry(text: "do widzenia", item: item, segmentIndex: nil)
        learnt.translationText = "до свидания"
        learnt.translationOrigin = .manual
        learnt.translationStatus = .ready
        learnt.learningLevel = 4
        learnt.levelChangedAt = .now
        learnt.createdAt = Date(timeIntervalSince1970: 1)
        if LaunchArguments.contains("--multilingual-fixture") {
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
    #endif
}
