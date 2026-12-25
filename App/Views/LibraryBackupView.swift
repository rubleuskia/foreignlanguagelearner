import SwiftUI
import SwiftData
import UniformTypeIdentifiers

/// Opened from Settings: the library's own backup, and the dictionary files of the older versions.
struct LibraryBackupView: View {
    @Environment(\.modelContext) private var context
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @State private var exporting = false
    @State private var exportFile: DictionaryJSONFile?
    @State private var importing = false
    @State private var legacyMode: DictionaryImportMode = .restore
    @State private var libraryPreview: LibraryBackupPreview?
    @State private var dictionaryPreview: DictionaryImportPreview?
    /// An error, or what the last import did.
    @State private var message: String?
    /// Set by a preview that finished its import and shown once its sheet is gone: a sheet covers the alert.
    @State private var completion: String?
    @State private var preparing = false

    /// `library-backup-<date>.json`, dated by the learner's calendar day rather than UTC's.
    static func exportFilename(on date: Date, in timeZone: TimeZone) -> String {
        let day = date.formatted(Date.ISO8601FormatStyle(timeZone: timeZone).year().month().day().dateSeparator(.dash))
        return "library-backup-\(day).json"
    }

    /// The date of a backup in the interface language, which can differ from the language of the phone.
    static func previewDate(_ date: Date, language: String = AppLanguage.current, timeZone: TimeZone = .current) -> String {
        date.formatted(Date.FormatStyle(date: .abbreviated, time: .shortened, locale: Locale(identifier: language), timeZone: timeZone))
    }

    var body: some View {
        Form { Group {
            Section {
                Button("Backup Library", systemImage: "square.and.arrow.up") { export() }
                    .accessibilityIdentifier("library.backup.export")
                Button("Import Library", systemImage: "square.and.arrow.down") {
                    legacyMode = .restore
                    #if DEBUG
                    if LaunchArguments.contains("--backup-import-fixture") { importFixture(); return }
                    #endif
                    importing = true
                }
                .accessibilityIdentifier("library.backup.import")
                if preparing { ProgressView(AppLanguage.text("Preparing library backup…")) }
            } footer: {
                Text("A backup keeps dictionary cards, studied words, reading positions and settings. It does not contain book text or recordings.")
            }
            Section("Import Dictionary JSON") {
                ForEach(DictionaryImportMode.allCases) { mode in
                    Button(AppLanguage.text(mode.rawValue)) {
                        legacyMode = mode
                        #if DEBUG
                        if LaunchArguments.contains("--backup-import-fixture") { importFixture(dictionaryOnly: true); return }
                        #endif
                        importing = true
                    }
                }
            }
        }.themeRows() }
        .disabled(!vocabulary.ready || preparing)
        .nativeForm()
        .navigationTitle(AppLanguage.text("Library backup"))
        .navigationBarTitleDisplayMode(.inline)
        .fileExporter(isPresented: $exporting, document: exportFile, contentType: .json,
                      defaultFilename: Self.exportFilename(on: .now, in: .current)) { result in
            if case .failure = result { message = "Cannot write the backup." }
            exportFile = nil
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { result in readImport(result) }
        .sheet(item: $libraryPreview, onDismiss: showCompletion) {
            LibraryBackupPreviewView(preview: $0) { completion = "Library restored." }
        }
        .sheet(item: $dictionaryPreview, onDismiss: showCompletion) {
            DictionaryImportPreviewView(preview: $0) { completion = "Dictionary imported." }
        }
        .alert("Library backup", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK") { message = nil }
        } message: { Text(AppLanguage.text(message ?? "")) }
    }

    private func showCompletion() {
        message = completion
        completion = nil
    }

    private func export() {
        guard !preparing else { return }
        guard vocabulary.ready else { message = ReadingVocabularyError.notReady.localizedDescription; return }
        preparing = true
        Task {
            defer { preparing = false }
            do {
                exportFile = try await LibraryBackupService.exportInBackground(context: context)
                exporting = true
            } catch { message = error.interfaceText }
        }
    }

    private func readImport(_ result: Result<URL, Error>) {
        do {
            let url = try result.get()
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            guard vocabulary.ready else { throw ReadingVocabularyError.notReady }
            let data = try Self.read(url)
            let header = try Self.header(data)
            if header["format"] as? String == LibraryBackupService.format {
                libraryPreview = try LibraryBackupService.preview(LibraryBackupService.decode(data), context: context)
            } else {
                let document = try DictionaryTransferService.decode(data)
                dictionaryPreview = DictionaryTransferService.preview(document: document, mode: legacyMode,
                    existing: try context.fetch(FetchDescriptor<DictionaryEntry>()),
                    existingVocabulary: try ReadingKnowledge.words(context: context))
            }
        } catch CocoaError.userCancelled { }
        catch { message = error.interfaceText }
    }

    #if DEBUG
    /// Stands in for the file picker, which UI tests cannot drive: the library's own backup, or the dictionary's, is
    /// the chosen file.
    private func importFixture(dictionaryOnly: Bool = false) {
        Task {
            do {
                let url = FileManager.default.temporaryDirectory.appending(path: "backup-import-example.json")
                let backup = dictionaryOnly
                    ? try DictionaryTransferService.export(entries: context.fetch(FetchDescriptor<DictionaryEntry>()), includeContext: true)
                    : try await LibraryBackupService.exportInBackground(context: context)
                try backup.data.write(to: url)
                readImport(.success(url))
            } catch { message = error.interfaceText }
        }
    }
    #endif

    static func read(_ url: URL) throws -> Data {
        guard let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize else {
            throw LibraryBackupError.invalid("Cannot read the backup.")
        }
        guard size <= LibraryBackupService.maximumBytes else {
            throw LibraryBackupError.invalid("Library backup exceeds 128 MiB.")
        }
        guard let data = try? Data(contentsOf: url, options: .mappedIfSafe) else {
            throw LibraryBackupError.invalid("Cannot read the backup.")
        }
        return data
    }

    static func header(_ data: Data) throws -> [String: Any] {
        guard let header = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw LibraryBackupError.invalid("Unsupported library backup format or version.")
        }
        return header
    }
}

private struct LibraryBackupPreviewView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @Environment(DictionaryTranslationCoordinator.self) private var coordinator
    @State var preview: LibraryBackupPreview
    let onRestored: () -> Void
    @State private var errorMessage: String?

    var body: some View {
        NavigationStack {
            Form {
                FormHeading("Import Library")
                Section {
                    LabeledContent("Backup date", value: LibraryBackupView.previewDate(preview.document.exportedAt))
                    LabeledContent("Matched books", value: "\(preview.matches.count) / \(preview.document.books.count)")
                    LabeledContent("Dictionary entries", value: "\(preview.dictionary.entries.count)")
                    LabeledContent("Studied reading words", value: "\(preview.dictionary.readingVocabulary?.words.count ?? 0)")
                    LabeledContent("Saved word explanations", value: "\(preview.document.wordExplanations.count)")
                    if preview.document.round != nil { Text("Includes unfinished training.") }
                    Text("Restores book and chapter progress, playback positions, dictionary details, learning levels, settings and prompts. Matching saved states are replaced; unrelated books and dictionary entries are kept.")
                        .font(.caption).foregroundStyle(.secondary)
                }
                Section("Book files") {
                    Text("Import the same books on this phone first, then import this backup. Books are matched by their text and audio layout, even if their title changed.")
                    Text("Book text, audio, subtitles and alignments are not included. Sign in to your account again on a new phone.")
                        .font(.caption).foregroundStyle(.secondary)
                }
                if !preview.issues.isEmpty {
                    Section("Resolve before restoring") {
                        ForEach(Array(preview.issues.enumerated()), id: \.offset) { _, issue in
                            Text(issue).foregroundStyle(.orange)
                        }
                    }
                }
            }
            .nativeForm()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Restore") { restore() }
                        .disabled(!preview.canRestore || !vocabulary.ready)
                        .accessibilityIdentifier("library.backup.restore")
                }
            }
            .alert("Restore failed", isPresented: Binding(get: { errorMessage != nil }, set: { if !$0 { errorMessage = nil } })) {
                Button("OK") { errorMessage = nil }
            } message: { Text(AppLanguage.text(errorMessage ?? "")) }
        }
    }

    private func restore() {
        do {
            guard vocabulary.ready else { throw ReadingVocabularyError.notReady }
            let fresh = try LibraryBackupService.preview(preview.document, context: context)
            guard fresh.canRestore, fresh.matches == preview.matches else {
                preview = fresh
                throw LibraryBackupError.invalid("Library changed. Review the updated matches before restoring.")
            }
            // Invalidates queued Apple translation results before restoring their saved state.
            for entry in preview.dictionary.entries { coordinator.cancel(entry.id) }
            let pending = try LibraryBackupService.restore(preview, context: context)
            try vocabulary.reload(context: context)
            pending.forEach { coordinator.enqueue($0, context: context) }
            onRestored()
            dismiss()
        } catch { errorMessage = error.interfaceText }
    }
}
