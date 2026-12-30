import SwiftUI
import SwiftData
import Translation

/// The dictionary is a reference: search, a status filter and phrases grouped by book.
/// Practice starts from one large Repeat button that opens the round sheet.
struct DictionaryView: View {
    @Environment(\.modelContext) private var context
    @Environment(DictionaryTranslationCoordinator.self) private var translationCoordinator
    @Query(sort: \DictionaryEntry.createdAt, order: .reverse) private var allEntries: [DictionaryEntry]
    @Query private var books: [LearningItem]
    @AppStorage(LearningRoundCheckpoint.key) private var savedRoundData = Data()
    @AppStorage(SourceLanguage.activeKey) private var activeLanguage = "pl"
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var search = ""
    @State private var filter: DictionaryFilter = .all
    @State private var showingRoundStart = false
    @State private var queuedLaunch: LearningLaunch?
    @State private var launch: LearningLaunch?
    @State private var pendingDeletion: DictionaryDeletion?
    @State private var errorMessage: String?

    private var entries: [DictionaryEntry] {
        SourceLanguage.entries(allEntries, language: activeLanguage)
            .filter { pendingDeletion?.ids.contains($0.id) != true }
    }
    private var languages: [SourceLanguage] {
        SourceLanguage.filterGroups(bookCodes: books.map(\.sourceLanguageCode), entryCodes: allEntries.map(\.sourceLanguageCode))
    }
    private var visibleEntries: [DictionaryEntry] {
        let query = SearchQuery(search)
        return entries.filter { entry in
            filter.includes(entry) && ([entry.text, entry.translationText, entry.userNote] + entry.questions.flatMap { [$0.question, $0.answer] })
                .contains { $0.map(query.matches) ?? false }
        }
    }
    /// Books in order of their latest saved phrase.
    private var groups: [(title: String, entries: [DictionaryEntry])] {
        var order: [String] = []
        var grouped: [String: [DictionaryEntry]] = [:]
        for entry in visibleEntries {
            if grouped[entry.sourceTitle] == nil { order.append(entry.sourceTitle) }
            grouped[entry.sourceTitle, default: []].append(entry)
        }
        return order.map { ($0, grouped[$0] ?? []) }
    }
    private var unfinishedRound: LearningRoundState? {
        savedRoundData.isEmpty ? nil : LearningRoundCheckpoint.peek(language: activeLanguage, entries: allEntries)
    }

    var body: some View {
        TimelineView(.periodic(from: .now, by: 30)) { _ in
            // While searching, only the filter stays above what is found: on a phone the rest took the list under the keyboard.
            let searching = !SearchQuery(search).isEmpty && !entries.isEmpty
            List { Group {
                if !searching {
                    header
                    OnboardingTip(step: .dictionary, allowed: !entries.isEmpty && launch == nil && !showingRoundStart)
                }
                if !entries.isEmpty, !searching {
                    practiceSection
                    Section {
                        LevelSummary(entries: entries)
                            .listRowBackground(Color.clear)
                            .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                    }
                }
                if entries.isEmpty {
                    ContentUnavailableView {
                        // Without the fixed height the row cuts the title to one line at accessibility sizes.
                        Label { WholeWords(AppLanguage.text("No saved phrases")).fixedSize(horizontal: false, vertical: true) } icon: { Image(systemName: "text.book.closed") }
                    } description: {
                        Text("Open a book in Library, tap a word, then choose Add to Dictionary. Text without audio works too.")
                    }
                        .listRowBackground(Color.clear)
                } else {
                    Section {
                        let picker = Picker("Show", selection: $filter) {
                            ForEach(DictionaryFilter.allCases) { option in
                                Text(option.title(count: option.count(in: entries))).tag(option)
                            }
                        }
                        // Four segments cannot hold accessibility-size words; a menu shows the chosen filter whole.
                        Group {
                            if typeSize.isAccessibilitySize { picker.pickerStyle(.menu) } else { picker.pickerStyle(.segmented) }
                        }
                        .accessibilityIdentifier("dictionary.filter")
                        .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                        .listRowBackground(Color.clear)
                    }
                    if visibleEntries.isEmpty {
                        Text(AppLanguage.text(SearchQuery(search).isEmpty ? filter.emptyMessage : "Nothing found"))
                            .foregroundStyle(Theme.textSecondary)
                            .accessibilityIdentifier("dictionary.empty-filter")
                            .listRowBackground(Color.clear)
                    }
                    ForEach(groups, id: \.title) { group in
                        Section {
                            ForEach(group.entries) { entry in
                                NavigationLink(value: entry) { DictionaryRow(entry: entry) }
                                    .accessibilityIdentifier("dictionary.entry.\(entry.text)")
                                    .swipeActions {
                                        Button(AppLanguage.text("Delete"), systemImage: "trash", role: .destructive) {
                                            scheduleDeletion(entry)
                                        }
                                    }
                            }
                        } header: {
                            WholeWords("\(group.title) · \(group.entries.count)").themeEyebrow()
                        }
                    }
                }
                ReadingVocabularyStatus()
            }.themeRows() }
        }
        .scrollContentBackground(.hidden)
        .background(NativeDesign.page)
        .interfaceTitle("Dictionary")
        .searchable(text: $search, prompt: Text(AppLanguage.text("Phrase or translation")))
        .autocorrectionDisabled()
        .navigationDestination(for: DictionaryEntry.self) { DictionaryEntryPage(entry: $0) }
        .task { activeLanguage = SourceLanguage.resolvedActive(activeLanguage, available: languages) }
        .onChange(of: languages.map(\.code)) { _, _ in
            activeLanguage = SourceLanguage.resolvedActive(activeLanguage, available: languages)
        }
        .safeAreaInset(edge: .bottom) { deletionToast }
        .onDisappear { if let pendingDeletion { commit(pendingDeletion) } }
        .sheet(isPresented: $showingRoundStart, onDismiss: {
            launch = queuedLaunch
            queuedLaunch = nil
        }) {
            RoundStartSheet(language: activeLanguage) { chosen in
                queuedLaunch = chosen
                showingRoundStart = false
            }
        }
        .fullScreenCover(item: $launch) { chosen in
            LearningSessionView(sourceLanguage: activeLanguage, launch: chosen)
        }
        .alert("Dictionary error", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
            Button("OK") { errorMessage = nil }
        } message: { Text(AppLanguage.text(errorMessage ?? "")) }
    }

    @ViewBuilder private var header: some View {
        Section {
            // The count and the language share a row until accessibility sizes, where they stack.
            let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout())
            VStack(alignment: .leading, spacing: 10) {
                layout {
                    Text(AppLanguage.format("%d phrases", entries.count)).themeEyebrow()
                        .accessibilityIdentifier("dictionary.count")
                    if !typeSize.isAccessibilitySize { Spacer() }
                    if languages.count > 1 {
                        Picker("Source language", selection: $activeLanguage) {
                            ForEach(languages) { Text($0.flaggedName).tag($0.code) }
                        }
                        .pickerStyle(.menu)
                        .tint(Theme.accent)
                        .accessibilityIdentifier("source-language.picker")
                    } else {
                        Text(languages.first?.flaggedName ?? SourceLanguage.polish.flaggedName)
                            .font(.subheadline)
                            .foregroundStyle(Theme.textSecondary)
                            .accessibilityIdentifier("source-language.current")
                    }
                }
            }
            .listRowBackground(Color.clear)
            // The list clips each row to its rounded shape, so the text must stay clear of the corners.
            .listRowInsets(EdgeInsets(top: 4, leading: 20, bottom: 4, trailing: 20))
        }
    }

    /// The main action of the screen: a large Repeat button, with the reason when nothing is ready.
    @ViewBuilder private var practiceSection: some View {
        let ready = LearningRoundPool.availableCount(from: entries)
        let canRepeatResting = entries.contains(where: \.isReviewEligible)
        Section {
            VStack(spacing: 12) {
                if let unfinishedRound {
                    Button { launch = .resume } label: {
                        PracticeRow(title: AppLanguage.text("Continue the round"),
                                    subtitle: AppLanguage.format("%d of %d answered", unfinishedRound.rightAttemptCount, unfinishedRound.totalSelectedCount))
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("dictionary.resume")
                }
                RepeatButton(ready: ready, enabled: ready > 0 || canRepeatResting) { showingRoundStart = true }
                if ready == 0 {
                    Text(nextReadyText)
                        .font(.subheadline)
                        .foregroundStyle(Theme.textSecondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity)
                        .accessibilityIdentifier("dictionary.repeat-empty")
                }
            }
            .listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 8, trailing: 0))
        }
    }

    private var nextReadyText: String {
        let waits = entries.filter(\.isReviewEligible).compactMap { LearningCooldown.remainingTime($0) }.filter { $0 > 0 }
        if let next = waits.min() { return AppLanguage.format("Nothing to repeat now. Next phrase in %@.", DueText.short(seconds: next)) }
        if entries.contains(where: { !$0.hasTranslation }) { return AppLanguage.text("Phrases are waiting for a translation") }
        return AppLanguage.text("Add phrases from your books")
    }

    @ViewBuilder private var deletionToast: some View {
        if let pendingDeletion {
            HStack(spacing: 12) {
                Text(AppLanguage.format("Deleted “%@”", pendingDeletion.title))
                    .font(.subheadline)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button(AppLanguage.text("Undo")) { self.pendingDeletion = nil }
                    .font(.subheadline.weight(.semibold))
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("dictionary.undo-delete")
            }
            .padding(.horizontal, 16)
            .nativeFloatingSurface()
            .padding(.horizontal, 16)
            .padding(.bottom, 8)
            .task(id: pendingDeletion.id) {
                do { try await Task.sleep(for: .seconds(4)) } catch { return }
                commit(pendingDeletion)
            }
        }
    }

    private func scheduleDeletion(_ entry: DictionaryEntry) {
        if let pendingDeletion { commit(pendingDeletion) }
        pendingDeletion = DictionaryDeletion(ids: [entry.id], title: entry.text)
    }

    private func commit(_ deletion: DictionaryDeletion) {
        guard pendingDeletion?.id == deletion.id else { return }
        pendingDeletion = nil
        do {
            for entry in allEntries where deletion.ids.contains(entry.id) {
                translationCoordinator.cancel(entry.id)
                ListeningMisses.remove(entry.id)
                context.delete(entry)
            }
            try context.save()
        } catch { context.rollback(); errorMessage = error.interfaceText }
    }
}

private struct DictionaryDeletion: Equatable {
    let id = UUID()
    let ids: Set<UUID>
    let title: String
}

enum DictionaryFilter: String, CaseIterable, Identifiable {
    case all, learning, ready, learnt
    var id: Self { self }

    @MainActor func includes(_ entry: DictionaryEntry) -> Bool {
        switch self {
        case .all: true
        case .learning: entry.learningLevel < 4
        case .ready: entry.isReadyForReview
        case .learnt: entry.learningLevel == 4
        }
    }

    @MainActor func count(in entries: [DictionaryEntry]) -> Int { entries.count(where: includes) }

    func title(count: Int) -> String {
        switch self {
        case .all: AppLanguage.text("All")
        case .learning: AppLanguage.format("Learning %d", count)
        case .ready: AppLanguage.format("To repeat %d", count)
        case .learnt: AppLanguage.text("Learnt")
        }
    }

    var emptyMessage: String {
        switch self {
        case .all: "No saved phrases"
        case .learning: "No phrases in progress"
        case .ready: "No phrases ready to repeat"
        case .learnt: "No learnt phrases yet"
        }
    }
}

private struct PracticeRow: View {
    let title: String
    let subtitle: String
    var body: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.body).foregroundStyle(Theme.textPrimary)
                Text(subtitle).font(.subheadline).foregroundStyle(Theme.textSecondary)
            }
            Spacer()
            Image(systemName: "arrow.right").foregroundStyle(Theme.accent).accessibilityHidden(true)
        }
        .padding(.horizontal, 16)
        .frame(minHeight: 56)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Theme.surface))
        .contentShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
    }
}

/// The screen's main action: full width and prominent while phrases are ready to repeat.
private struct RepeatButton: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let ready: Int
    let enabled: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                // At accessibility sizes the icons would leave the title too little width for one word.
                if !typeSize.isAccessibilitySize {
                    Image(systemName: "arrow.triangle.2.circlepath")
                        .font(.title2.weight(.semibold))
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(ready > 0 ? AppLanguage.format("Repeat %d phrases", ready) : AppLanguage.text("Repeat phrases"))
                        .font(.title3.weight(.semibold))
                    if ready > 0 {
                        Text(RoundEstimate.text(count: min(ready, 10)))
                            .font(.subheadline)
                            .opacity(0.85)
                    }
                }
                Spacer(minLength: 0)
                if !typeSize.isAccessibilitySize { Image(systemName: "chevron.right").font(.headline).accessibilityHidden(true) }
            }
            .foregroundStyle(ready > 0 ? Theme.onAccent : Theme.accent)
            .padding(.horizontal, 20)
            .frame(maxWidth: .infinity, minHeight: 76)
            .background(RoundedRectangle(cornerRadius: 20, style: .continuous)
                .fill(ready > 0 ? Theme.accent : Theme.accentWash))
            .contentShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.5)
        .accessibilityIdentifier("dictionary.repeat")
    }
}

/// How many phrases are on each learning level, with the level's name under its dots.
private struct LevelSummary: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let entries: [DictionaryEntry]
    var body: some View {
        Group {
            // A quarter of the width cannot hold a level's name at accessibility sizes, so each level gets a row.
            if typeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 12) {
                    ForEach(1...4, id: \.self) { level in
                        HStack(spacing: 12) {
                            LevelDots(level: level)
                            name(level)
                            Spacer(minLength: 8)
                            count(level).fixedSize()
                        }
                    }
                }
                .padding(.horizontal, 16)
            } else {
                HStack(alignment: .top, spacing: 8) {
                    ForEach(1...4, id: \.self) { level in
                        VStack(spacing: 6) {
                            LevelDots(level: level)
                            count(level)
                            name(level).lineLimit(1).minimumScaleFactor(0.8)
                        }
                        .frame(maxWidth: .infinity)
                    }
                }
            }
        }
        .padding(.vertical, 12)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Theme.surface))
    }

    private func count(_ level: Int) -> some View {
        Text("\(entries.count(where: { $0.learningLevel == level }))")
            .font(.title3.weight(.semibold).monospacedDigit())
            .foregroundStyle(Theme.textPrimary)
            .accessibilityIdentifier("dictionary.stats.level.\(level)")
    }

    private func name(_ level: Int) -> some View {
        WholeWords(AppLanguage.text(LearningLevel.title(level)))
            .font(.caption)
            .foregroundStyle(Theme.textSecondary)
    }
}

/// Two lines of text and the level on the right, so a screen holds about ten phrases. At accessibility sizes the level
/// goes under the text, which then has the whole width and as many lines as it needs.
struct DictionaryRow: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let entry: DictionaryEntry
    var body: some View {
        let stacks = typeSize.isAccessibilitySize
        let layout = stacks ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(alignment: .center, spacing: 12))
        layout {
            VStack(alignment: .leading, spacing: 3) {
                WholeWords(entry.text)
                    .font(Theme.serif(.title3))
                    .foregroundStyle(Theme.textPrimary)
                    .lineLimit(stacks ? nil : 2)
                if let translation = entry.translationText?.trimmingCharacters(in: .whitespacesAndNewlines),
                   !translation.isEmpty, entry.translationStatus == .ready {
                    WholeWords(translation)
                        .font(.subheadline)
                        .foregroundStyle(Theme.textSecondary)
                        .lineLimit(stacks ? nil : 2)
                        .accessibilityIdentifier("dictionary.row-translation")
                } else {
                    TranslationStatusLabel(entry: entry)
                }
            }
            if !stacks { Spacer(minLength: 8) }
            VStack(alignment: stacks ? .leading : .trailing, spacing: 6) {
                LevelDots(level: entry.learningLevel)
                WholeWords(DueText.label(for: entry))
                    .font(.caption)
                    .foregroundStyle(entry.isReadyForReview ? Theme.accent : Theme.textSecondary)
                    .accessibilityIdentifier("dictionary.cooldown")
            }
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }
}

/// The state of a phrase without a ready translation, in words a learner understands.
struct TranslationStatusLabel: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let entry: DictionaryEntry
    var body: some View {
        Group {
            // The words say it all; at accessibility sizes the icon only takes width from them.
            if typeSize.isAccessibilitySize { WholeWords(AppLanguage.text(text)) }
            else { Label(AppLanguage.text(text), systemImage: icon) }
        }
            .font(.subheadline)
            .foregroundStyle(entry.translationStatus == .failed ? Theme.Answer.negativeText : Theme.textSecondary)
    }
    private var text: String {
        switch entry.translationStatus {
        case .pending, .translating: "Translation will appear later"
        case .needsDownload: "Language download needed"
        case .failed: "Translation failed"
        case .unsupported: "Automatic translation unavailable"
        case .ready: "No translation yet"
        }
    }
    private var icon: String {
        switch entry.translationStatus {
        case .failed, .unsupported: "exclamationmark.triangle"
        case .needsDownload: "arrow.down.circle"
        default: "clock"
        }
    }
}

/// Four dots for the four learning levels.
struct LevelDots: View {
    let level: Int
    var body: some View {
        HStack(spacing: 4) {
            ForEach(1...4, id: \.self) { index in
                Circle()
                    .fill(index <= level ? Theme.accent : Theme.divider)
                    .frame(width: 6, height: 6)
            }
        }
        .accessibilityElement()
        .accessibilityLabel(AppLanguage.format("Level %d, %@", level, AppLanguage.text(LearningLevel.title(level))))
    }
}

/// Short repeat times for rows: "to repeat", "in 2 d", "learnt". The dots next to it show the level.
enum DueText {
    @MainActor static func label(for entry: DictionaryEntry) -> String {
        guard entry.isReviewEligible else { return entry.learningLevel == 1 ? AppLanguage.text("new") : "" }
        guard let remaining = LearningCooldown.remainingTime(entry) else { return "" }
        if entry.learningLevel == 4 { return remaining > 0 ? AppLanguage.text("learnt") : AppLanguage.text("check is due") }
        return remaining > 0 ? AppLanguage.format("in %@", short(seconds: remaining)) : AppLanguage.text("to repeat")
    }

    static func short(seconds: TimeInterval) -> String {
        let minutes = Int(ceil(max(0, seconds) / 60))
        if minutes >= 1440 { return AppLanguage.format("%d d", Int((Double(minutes) / 1440).rounded(.up))) }
        if minutes >= 60 { return AppLanguage.format("%d h", Int((Double(minutes) / 60).rounded(.up))) }
        return AppLanguage.format("%d min", max(1, minutes))
    }
}

enum RoundEstimate {
    /// About twenty seconds per card, rounded up to whole minutes.
    static func text(count: Int) -> String {
        AppLanguage.format("about %d min", max(1, Int((Double(count) * 20 / 60).rounded(.up))))
    }
}

struct DictionaryImportPreviewView: View {
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @Environment(DictionaryTranslationCoordinator.self) private var coordinator
    @State var preview: DictionaryImportPreview
    let onImported: () -> Void
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            Form { Group {
                FormHeading("Import Preview")
                Section("Mode") {
                    Text(AppLanguage.text(preview.mode.rawValue))
                    if preview.mode == .restore {
                        Text("Restores saved details and learning progress for matching entries. Other entries stay in the dictionary.")
                            .font(.caption).foregroundStyle(Theme.textSecondary)
                    }
                    Text("Audio files are not included. Saved audio links work only while the original source book is available on this device.")
                        .font(.caption).foregroundStyle(Theme.textSecondary)
                    if preview.document.schemaVersion == 1 {
                        Text("This older backup does not contain word explanations, personal notes or audio links.")
                            .font(.caption).foregroundStyle(Theme.textSecondary)
                    }
                }
                Section("Changes") {
                    LabeledContent("New entries", value: "\(preview.additions)")
                    LabeledContent("Translation updates", value: "\(preview.translationChanges)")
                    if preview.mode == .restore {
                        LabeledContent("Entries to restore", value: "\(preview.restorations)")
                    }
                    LabeledContent("Conflicts kept local", value: "\(preview.conflicts)")
                    LabeledContent("Unchanged", value: "\(preview.unchanged)")
                    LabeledContent("Skipped", value: "\(preview.skipped)")
                }
                if let words = preview.document.readingVocabulary?.words {
                    Section("Words from read texts") {
                        if preview.mode == .translations { Text(AppLanguage.format("%d reading words will be skipped. This mode updates translations only.", words.count)) }
                        else {
                            LabeledContent("New studied words", value: "\(preview.vocabularyAdditions)")
                            LabeledContent("Already studied", value: "\(preview.vocabularyDuplicates)")
                            Text("Reading vocabulary is merged. No local studied words are removed. Books and chapter marks are not restored.").font(.caption)
                        }
                    }
                }
                if preview.conflicts > 0 { Text("Conflicting local translations and entry identities will be kept unchanged.").foregroundStyle(Theme.textSecondary) }
            }.themeRows() }
            .nativeForm()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Apply") { apply() } }
            }
            .alert("Import failed", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) { Button("OK") {} } message: { Text(AppLanguage.text(errorMessage ?? "")) }
        }
    }
    private func apply() {
        do {
            guard vocabulary.ready else { throw ReadingVocabularyError.notReady }
            let current = DictionaryTransferService.preview(document: preview.document, mode: preview.mode,
                existing: try context.fetch(FetchDescriptor<DictionaryEntry>()),
                existingVocabulary: try ReadingKnowledge.words(context: context))
            if current.vocabularySnapshot != preview.vocabularySnapshot {
                preview = current
                throw ReadingVocabularyError.changed
            }
            let pending = try DictionaryTransferService.apply(preview, context: context)
            if preview.mode == .restore {
                for entry in preview.document.entries { coordinator.cancel(entry.id) }
            }
            try vocabulary.reload(context: context)
            pending.forEach { coordinator.enqueue($0, context: context) }
            onImported()
            dismiss()
        } catch { errorMessage = error.interfaceText }
    }
}

