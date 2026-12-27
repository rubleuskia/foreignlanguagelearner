import SwiftData
import SwiftUI
import UniformTypeIdentifiers

struct BookImportView: View {
    enum Source: String, CaseIterable, Identifiable {
        case text = "Book text", audio = "Audio file"
        var id: Self { self }
        var detail: String {
            switch self {
            case .text: return "UTF-8 TXT. Read and save phrases now; add audio later."
            case .audio: return "Listen now; add book text later."
            }
        }
        var symbol: String { self == .text ? "doc.text" : "headphones" }
    }
    private enum FileChoice { case audio, text, archive, cover }
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    /// A synchronized book prepared by the service, and the id the service gave it: its place is asked for under that id, so
    /// importing the result again is the same book.
    var suppliedArchive: URL? = nil
    var personalBookID: UUID? = nil
    var libraryBook: LibraryBook? = nil
    var item: LearningItem? = nil
    var action: BookResourceAction? = nil
    @State private var step = 0
    @State private var source: Source = .text
    @State private var audioURL: URL?
    @State private var textURL: URL?
    @State private var archiveURL: URL?
    @State private var choice: FileChoice = .text
    @State private var picking = false
    @State private var preview: BookImportService.Preview?
    @State private var selectedTranscript: String?
    @State private var title = SuggestedTitle()
    @State private var coverSelection = "cover-books"
    @State private var coverData: Data?
    private var archiveCoverURL: URL? {
        guard let preview, preview.coverFilename != nil else { return nil }
        return BookImportService.stagingRoot.appending(path: preview.id.uuidString).appending(path: "archive-cover.jpg")
    }
    @State private var language = UserDefaults.standard.string(forKey: SourceLanguage.importKey) ?? "pl"
    @State private var expectedRevision = ""
    @State private var working = false
    @State private var error: String?
    @State private var work: Task<Void, Never>?
    /// Names this new book to the account backend; kept for the whole wizard so a retry does not use another free place.
    @State private var claimID = UUID()
    @State private var limit: LibraryLimit?
    /// Why an own book cannot be added now; asked for again when the Premium page closes.
    @State private var obstacle: LibraryLimit?
    private let gate = PersonalBookGate.live
    @Environment(\.openImportedBook) private var openImportedBook
    private var addsPersonalBook: Bool { item == nil && libraryBook == nil }
    @State private var result: LearningItem?
    @State private var alreadyImported = false
    @State private var confirming = false
    @State private var legacyImport = false
    @State private var aligning = false
    @State private var service = BookImportService()
    @State private var validator = BookSynchronizationValidator()
    @State private var wordPreview: VocabularyImportPreview?
    @State private var wordError: String?
    @State private var wordPreviewKey = ""
    private var previewKey: String { "\(preview?.id.uuidString ?? ""):\(selectedTranscript ?? ""):\(textURL?.absoluteString ?? ""):\(language)" }
    private var hasPreviewText: Bool { selectedTranscript != nil || preview?.tracks.contains(where: { $0.subtitleFilename != nil }) == true }

    private var usesArchive: Bool { suppliedArchive != nil || action == .synchronization }
    private var canCheck: Bool { usesArchive ? archiveURL != nil : audioURL != nil || textURL != nil }
    private var replacing: Bool {
        guard let item, let action else { return false }
        switch action {
        case .text: return item.hasText
        case .audio: return item.hasAudio
        case .synchronization: return item.tracks.contains { $0.subtitleFilename != nil }
        }
    }
    private var fileTypes: [UTType] {
        switch choice {
        case .audio: return [.audio]
        case .text: return [.plainText]
        case .archive: return [.zip]
        case .cover: return [.image]
        }
    }

    var body: some View {
        NavigationStack {
            Form {
                if let result {
                    Section {
                        Label(AppLanguage.text(alreadyImported ? "Already in library" : item == nil ? "Book added" : "Book updated"), systemImage: "checkmark.circle.fill")
                        Text(AppLanguage.text(result.resourceStatus))
                        Button(AppLanguage.text(result.hasText ? "Start reading" : "Start listening")) { openImportedBook(result) }
                        .accessibilityIdentifier("import.open-book")
                    }
                } else if step == 0 {
                    Section {
                        Button { aligning = true } label: {
                            Label {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text(AppLanguage.text("Audio and text")).font(.headline).foregroundStyle(.primary)
                                    Text(AppLanguage.text("Choose the recording and the text of one book. We synchronize them, so the text follows the voice."))
                                        .font(.caption).foregroundStyle(.secondary)
                                }.padding(.vertical, 6)
                            } icon: { Image(systemName: "text.line.first.and.arrowtriangle.forward").foregroundStyle(.tint) }
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("import.source.aligned")
                    } header: { Text("What do you have?") }
                    Section {
                        ForEach(Source.allCases) { value in
                            Button {
                                audioURL = nil; textURL = nil; archiveURL = nil; title = SuggestedTitle()
                                source = value; step = 1
                            } label: {
                                Label {
                                    VStack(alignment: .leading, spacing: 6) {
                                        Text(AppLanguage.text(value.rawValue)).foregroundStyle(.primary)
                                        Text(AppLanguage.text(value.detail)).font(.caption).foregroundStyle(.secondary)
                                    }.padding(.vertical, 6)
                                } icon: { Image(systemName: value.symbol).foregroundStyle(.tint) }
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("import.source.\(value.id)")
                        }
                    } header: { Text(AppLanguage.text("Only one of them")) } footer: {
                        Text("Start with text or audio. Add missing files to the same book later from its ⋮ menu.")
                    }
                    Section {
                        Button("Audio or video with SRT / VTT subtitles") { unlessStopped { legacyImport = true } }
                    }
                } else if step == 1 {
                    Section {
                        if usesArchive {
                            fileButton(archiveURL?.lastPathComponent ?? "Choose ZIP", choice: .archive)
                        } else {
                            if source == .audio { fileButton(audioURL?.lastPathComponent ?? "Choose audio", choice: .audio) }
                            else { fileButton(textURL?.lastPathComponent ?? "Choose TXT", choice: .text) }
                        }
                    } header: { Text("Step 1 of 2 · Choose files") } footer: {
                        Text(AppLanguage.text(action == .synchronization
                            ? "Choose a complete synchronized book package made from the same recordings and text. Audio is checked in the displayed track order."
                            : "Text: UTF-8 TXT up to 10 MB. Audio: one MP3, M4A or WAV file."))
                    }
                    Button("Check files") { checkFiles() }
                        .disabled(!canCheck || working)
                        .accessibilityIdentifier("import.check")
                } else if let value = preview {
                    if item == nil {
                        BookCoverPicker(selection: $coverSelection, customData: coverData, archiveURL: archiveCoverURL) {
                            choice = .cover; picking = true
                        }
                    }
                    Section("Step 2 of 2 · Review book") {
                        TextField("Title", text: $title.text).disabled(item != nil)
                        Picker("Book language", selection: $language) {
                            ForEach(readingLanguages) { Text($0.name).tag($0.code) }
                        }.disabled(item != nil || value.isManifestPackage)
                        if value.transcriptCandidates.count > 1 && textURL == nil {
                            Picker("Book text", selection: Binding(get: { selectedTranscript ?? "" }, set: { selectedTranscript = $0.isEmpty ? nil : $0 })) {
                                Text("Choose TXT or continue without text").tag("")
                                ForEach(value.transcriptCandidates, id: \.self) { Text($0).tag($0) }
                            }
                        }
                        LabeledContent("Text", value: textURL?.lastPathComponent ?? selectedTranscript
                            ?? AppLanguage.text(item?.hasText == true ? "Already in the book" : "Add later"))
                        LabeledContent("Audio tracks", value: value.tracks.isEmpty && item?.hasAudio == true
                            ? AppLanguage.text("Already in the book") : "\(value.tracks.count)")
                        Text(AppLanguage.text(value.tracks.contains { $0.alignmentStatus.hasTimedTranscript }
                            ? "Synchronization included. Tracks marked for review may need timing corrections."
                            : "No synchronization. You can read and listen independently, and add synchronization later."))
                            .font(.caption).foregroundStyle(.secondary)
                        if !value.isManifestPackage && !value.tracks.isEmpty {
                            Text("Check the track order. Drag rows to reorder.").font(.caption)
                        }
                    }
                    if !value.tracks.isEmpty {
                        Section("Track order") {
                            ForEach(value.tracks) { track in
                                VStack(alignment: .leading) {
                                    Text(track.title)
                                    Text(track.sourcePath).font(.caption).foregroundStyle(.secondary)
                                }
                            }.onMove { from, to in
                                guard !value.isManifestPackage else { return }
                                preview?.tracks.move(fromOffsets: from, toOffset: to)
                            }.moveDisabled(value.isManifestPackage)
                        }
                    }
                    if value.ignoredFileCount > 0 { Text(AppLanguage.format("%d unrelated files will be ignored.", value.ignoredFileCount)) }
                    if hasPreviewText && action != .audio {
                        Section("Reading vocabulary") {
                            ReadingVocabularyStatus()
                            VocabularyStatisticsView(words: wordPreviewKey == previewKey ? wordPreview?.words : nil, language: language, error: wordError, showsBars: item == nil)
                            if wordError != nil { Button("Retry word count") { Task { await countWords() } } }
                        }
                    }
                    // The first text or audio of a book changes nothing else; synchronization always sets conditions for the files.
                    if let action, replacing || action == .synchronization { Section("Effect on this book") { Text(AppLanguage.text(consequences(action))) } }
                    Button(AppLanguage.text(item == nil ? "Add book" : "Save changes")) {
                        if replacing { confirming = true } else { commit() }
                    }
                    .disabled(working || title.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                              || (action == .text && selectedTranscript == nil && textURL == nil)
                              || (hasPreviewText && action != .audio && (wordPreview == nil || wordPreviewKey != previewKey || !vocabulary.ready)))
                    .buttonStyle(.borderedProminent).controlSize(.large)
                    .accessibilityIdentifier("import.commit")
                    // The bubble points at the view the dialog belongs to.
                    .confirmationDialog("Replace existing files?", isPresented: $confirming, titleVisibility: .visible) {
                        Button("Replace and save", role: .destructive) { commit() }
                        Button("Cancel", role: .cancel) { }
                    } message: { Text(action.map { AppLanguage.text(consequences($0)) } ?? "") }
                    .listRowBackground(Color.clear)
                }
                if working { ProgressView("Checking and preparing files…") }
            }
            .scrollContentBackground(.hidden)
            .background(BookLibraryDesign.background)
            .tint(Theme.accent)
            .environment(\.editMode, .constant(step == 2 && result == nil ? .active : .inactive))
            .disabled(working)
            .errorBanner(error.map(AppLanguage.text), identifier: "import.error") {
                if step == 2 { Button("Check files again") { step = 1; error = nil } }
            }
            .navigationTitle(AppLanguage.text(item == nil ? "Add book" : "Update book"))
            // A large title stays on one line and was cut at the largest text sizes ("Добавить…").
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(AppLanguage.text(result == nil ? "Cancel" : "Done")) { close() }
                }
                if step > (action == nil ? 0 : 1) && result == nil {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("Back") { step -= 1; error = nil }.disabled(working)
                    }
                }
            }
            .interactiveDismissDisabled(working)
            .fileImporter(isPresented: $picking, allowedContentTypes: fileTypes) { value in
                switch value {
                case .success(let url):
                    switch choice {
                    case .audio: audioURL = url
                    case .text: textURL = url
                    case .archive: archiveURL = url
                    case .cover:
                        working = true
                        work = Task {
                            defer { working = false }
                            do {
                                let data = try await Task.detached(priority: .userInitiated) { try BookCoverService.load(url) }.value
                                try Task.checkCancellation()
                                coverData = data; coverSelection = "custom"
                            } catch is CancellationError { }
                            catch { self.error = error.interfaceText }
                        }
                    }
                    error = nil
                case .failure(let failure): error = failure.interfaceText
                }
            }
            .sheet(isPresented: $legacyImport) { ImportItemView { result = $0 } }
            .sheet(isPresented: $aligning) { CloudAlignmentView() }
            .libraryLimitSheet($limit)
            .task { if addsPersonalBook, personalBookID == nil { limit = await gate.obstacle() } }
            .onChange(of: limit) { _, shown in
                if let shown { obstacle = shown } else { Task { obstacle = await gate.obstacle() } }
            }
            .task(id: previewKey) { await countWords() }
            .onAppear {
                if let suppliedArchive, step == 0 {
                    archiveURL = suppliedArchive; step = 1
                    checkFiles()
                }
                #if DEBUG
                if ProcessInfo.processInfo.arguments.contains("--uitesting"),
                   ProcessInfo.processInfo.arguments.contains("--cover-import-fixture"), item == nil, step == 0 {
                    let url = FileManager.default.temporaryDirectory.appending(path: "cover-import-example.txt")
                    do {
                        try Data("A small story about reading books.".utf8).write(to: url)
                        source = .text; textURL = url; title.text = "Cover import example"; language = "en"
                        checkFiles()
                    } catch { self.error = error.interfaceText }
                }
                #endif
                if let item, let action, step == 0 {
                    expectedRevision = item.resourceRevision; title.text = item.title; language = item.sourceLanguageCode
                    source = action == .text ? .text : .audio
                    step = 1
                    #if DEBUG
                    if ProcessInfo.processInfo.arguments.contains("--uitesting"),
                       ProcessInfo.processInfo.arguments.contains("--book-files-fixture"), action != .synchronization {
                        // Another screen has changed the book since the wizard was opened, so it refuses to save.
                        if LaunchArguments.contains("--changed-book-fixture") { expectedRevision = "another" }
                        // Stands in for the file picker, which UI tests cannot drive.
                        let url = FileManager.default.temporaryDirectory.appending(path: "replace-text-example.txt")
                        do {
                            if action == .audio { audioURL = try SubtitleImportUIFixture.files().0 }
                            else { try Data("A replaced story. Anna reads a brave cat story.".utf8).write(to: url); textURL = url }
                        } catch { self.error = error.interfaceText }
                    }
                    #endif
                }
            }
            .onDisappear { work?.cancel(); if let preview { Task { await service.cancel(preview) } } }
        }
    }

    private var readingLanguages: [SourceLanguage] {
        var values = SourceLanguage.supported
        if !values.contains(where: { $0.code == language }) { values.append(.init(code: language, name: SourceLanguage.name(for: language))) }
        return values.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    private func fileButton(_ label: String, choice: FileChoice) -> some View {
        Button(AppLanguage.text(label)) { unlessStopped { self.choice = choice; picking = true } }
    }

    /// Files are chosen only when the book has a place; otherwise the Premium page says why not.
    private func unlessStopped(_ action: () -> Void) {
        if let obstacle { limit = obstacle } else { action() }
    }

    private func consequences(_ action: BookResourceAction) -> String {
        switch action {
        case .text: return "The new text replaces the current text and resets its reading position, completion and synchronization. Saved phrases, translations and studied words stay. Audio links on saved phrases will be cleared."
        case .audio: return "This replaces the entire audio track set. Book text and saved phrases stay. Playback starts from the beginning; synchronization, chapter completion and old phrase audio links are cleared."
        case .synchronization: return "Audio and text must match this book. Track identities and manual audio boundaries stay; old phrase cue links are cleared because subtitle segmentation may change."
        }
    }

    private func checkFiles() {
        working = true; error = nil
        work = Task {
            defer { working = false }
            do {
                if let preview { await service.cancel(preview); self.preview = nil }
                let value: BookImportService.Preview
                if usesArchive, let archiveURL { value = try await service.previewArchive(archiveURL) }
                else { value = try await service.previewFiles(audio: audioURL, text: textURL) }
                guard !Task.isCancelled else { await service.cancel(value); return }
                preview = value; selectedTranscript = value.selectedTranscript
                if item == nil, coverData == nil {
                    let name = libraryBook?.metadata.coverName ?? "cover-books"
                    coverSelection = value.coverFilename == nil ? (BookCoverService.bundled.contains(name) ? name : "cover-books") : "archive"
                }
                if item == nil { title.suggest(value.title); if value.isManifestPackage { language = SourceLanguage.canonical(value.sourceLanguage) } }
                if action == .synchronization && !value.isManifestPackage { throw BookManifestError.invalid("Synchronization requires a complete package with a manifest, text and audio.") }
                step = 2
            } catch { self.error = error.interfaceText }
        }
    }

    private func commit() {
        guard let preview else { return }
        working = true; error = nil
        work = Task {
            defer { working = false }
            var pending: BookImportService.Prepared?
            do {
                if let libraryBook,
                   let existing = BuiltinLibraryIdentity.existing(bookID: libraryBook.id,
                       items: try context.fetch(FetchDescriptor<LearningItem>())) {
                    alreadyImported = true; result = existing
                    return
                }
                _ = try VocabularyTokenizer.language(language)
                let reviewed = try await service.vocabularyPreview(preview, transcriptPath: selectedTranscript, externalTranscript: nil)
                if hasPreviewText && action != .audio, reviewed.fingerprint != wordPreview?.fingerprint {
                    wordPreview = reviewed; wordPreviewKey = previewKey
                    throw ReadingVocabularyError.changed
                }
                if item == nil { UserDefaults.standard.set(language, forKey: SourceLanguage.importKey) }
                let prepared = try await service.prepare(preview, title: title.text, sourceLanguage: language,
                    orderedTracks: preview.tracks, transcriptPath: selectedTranscript,
                    externalTranscript: nil,
                    coverData: item == nil && coverSelection == "custom" ? coverData : nil,
                    useArchiveCover: item != nil || coverSelection == "archive")
                let stagedWords = try await service.vocabularyPreview(prepared)
                guard stagedWords.fingerprint == reviewed.fingerprint else { throw ReadingVocabularyError.changed }
                try Task.checkCancellation()
                if let item, let action {
                    if action == .synchronization {
                        try await validator.validate(prepared, existing: BookResourceUpdateService.synchronizationTracks(item),
                            directory: MediaImportService.directory(for: item.id), transcriptFilename: item.transcriptFilename)
                    }
                    try Task.checkCancellation()
                    try BookResourceUpdateService.apply(prepared, to: item, action: action,
                        expectedRevision: expectedRevision, context: context)
                    await service.cancel(preview)
                    result = item
                } else {
                    let segments = prepared.tracks.isEmpty ? try TranscriptParser.parse(
                        String(contentsOf: prepared.stagedBookDirectory.appending(path: prepared.transcriptFilename), encoding: .utf8), extension: "txt").segments : []
                    if addsPersonalBook { try await gate.claim(personalBookID ?? claimID); try Task.checkCancellation() }
                    try await service.movePreparedToLibrary(prepared)
                    pending = prepared
                    try Task.checkCancellation()
                    let added = LearningItem(id: prepared.itemID, title: prepared.title,
                        mediaKind: prepared.tracks.isEmpty ? "text" : "audio", mediaFilename: "",
                        transcriptFilename: prepared.transcriptFilename, duration: prepared.duration,
                        segments: segments, sourceLanguageCode: prepared.sourceLanguage,
                        tracks: prepared.tracks, lastTrackID: prepared.tracks.first?.id)
                    added.coverFilename = prepared.coverFilename ?? ""
                    added.bundledCoverName = BookCoverService.bundled.contains(coverSelection) ? coverSelection : "cover-books"
                    added.readingVocabularyMigrationVersion = 1
                    let saved = try BuiltinLibraryIdentity.commit(added, bookID: libraryBook?.id, context: context)
                    if saved.id != added.id {
                        await service.rollback(prepared)
                        pending = nil
                        await service.cancel(preview)
                        alreadyImported = true; result = saved
                        return
                    }
                    await service.complete(prepared)
                    pending = nil
                    result = added
                }
            } catch {
                if let pending { await service.rollback(pending) }
                limit = error as? LibraryLimit
                self.error = error.interfaceText
            }
        }
    }

    private func countWords() async {
        guard let preview else { wordPreview = nil; return }
        let key = previewKey
        wordError = nil
        do {
            let value = try await service.vocabularyPreview(preview, transcriptPath: selectedTranscript, externalTranscript: nil)
            try Task.checkCancellation()
            guard key == previewKey else { return }
            wordPreview = value; wordPreviewKey = key
        } catch is CancellationError { }
        catch { if key == previewKey { wordPreview = nil; wordError = error.interfaceText } }
    }

    private func close() {
        work?.cancel()
        if let preview { Task { await service.cancel(preview) } }
        dismiss()
    }
}
