import AVFoundation
import SwiftUI
import SwiftData
import UniformTypeIdentifiers

/// Audio or video with an SRT, WebVTT or TXT transcript, opened from the import wizard, which shows the added book.
struct ImportItemView: View {
    let added: (LearningItem) -> Void
    private enum FileChoice { case media, transcript }
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @State private var media: URL?
    @State private var transcript: URL?
    @State private var fileChoice: FileChoice = .media
    @State private var pickingFile = false
    @State private var importing = false
    @State private var errorMessage: String?
    /// Names this new book to the account backend; a retry on the same screen does not use another free place.
    @State private var claimID = UUID()
    @State private var limit: LibraryLimit?
    private let gate = PersonalBookGate.live
    @State private var splitIntoParts = false
    @State private var partMinutes = 10
    @State private var sourceLanguageCode = UserDefaults.standard.string(forKey: SourceLanguage.importKey) ?? "pl"
    @State private var sourceLanguages = [SourceLanguage.polish]

    @State private var wordPreview: VocabularyImportPreview?
    @State private var wordPreviewKey: String?
    @State private var wordError: String?
    private var previewKey: String { "\(transcript?.absoluteString ?? ""):\(sourceLanguageCode)" }

    var body: some View {
        NavigationStack {
            Form {
                FormHeading("Add material")
                Section("Media") {
                    Button(media?.lastPathComponent ?? AppLanguage.text("Choose audio or video")) {
                        fileChoice = .media; pickingFile = true
                    }
                        .accessibilityIdentifier("import.media")
                }
                Section {
                    Button(transcript?.lastPathComponent ?? AppLanguage.text("Choose transcript")) {
                        fileChoice = .transcript; pickingFile = true
                    }
                        .accessibilityIdentifier("import.transcript")
                } header: { Text("Transcript") } footer: {
                    Text("SRT and WebVTT support synchronized scrolling. Plain UTF-8 text supports reading and phrase selection.")
                }
                Section {
                    Picker("Source language", selection: $sourceLanguageCode) {
                        ForEach(sourceLanguages) { language in Text(SourceLanguage.name(for: language.code)).tag(language.code) }
                    }.accessibilityIdentifier("import.language")
                } header: { Text("Language") } footer: { Text("Used to translate saved phrases into Russian.") }
                Section {
                    Toggle("Split into parts", isOn: $splitIntoParts).accessibilityIdentifier("import.split")
                    if splitIntoParts { Stepper(AppLanguage.format("Part length: %d min", partMinutes), value: $partMinutes, in: 1...60) }
                } header: { Text("Parts") } footer: { Text("Parts share the imported media file. Splitting requires a timed SRT or WebVTT transcript.") }
                if transcript != nil {
                    Section("Reading vocabulary") {
                        ReadingVocabularyStatus()
                        VocabularyStatisticsView(words: wordPreviewKey == previewKey ? wordPreview?.words : nil,
                                                 language: sourceLanguageCode, error: wordError)
                        if wordError != nil { Button("Retry word count") { Task { await countWords() } } }
                    }
                }
                if importing { ProgressView("Importing…") }
            }
            .nativeForm()
            .errorBanner(errorMessage.map(AppLanguage.text), identifier: "import.error")
            // The message is about the files and the parts as they were.
            .onChange(of: [media?.absoluteString, transcript?.absoluteString, "\(splitIntoParts) \(partMinutes)"]) { errorMessage = nil }
            .fileImporter(isPresented: $pickingFile, allowedContentTypes: fileChoice == .media
                ? [.audio, .movie]
                : [.plainText, UTType(filenameExtension: "srt") ?? .data, UTType(filenameExtension: "vtt") ?? .data]) { result in
                switch result {
                case .success(let url):
                    if fileChoice == .media { media = url } else { transcript = url }
                case .failure(let error): errorMessage = error.interfaceText
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(importing) }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Import") { Task { await importItem() } }
                        .nativePrimaryAction()
                        .disabled(media == nil || transcript == nil || importing || !vocabulary.ready || wordPreviewKey != previewKey || wordPreview == nil)
                }
            }
            .disabled(importing)
            .interactiveDismissDisabled(importing)
            .task(id: previewKey) { await countWords() }
            #if DEBUG
            .onAppear {
                // Stands in for the file picker, which UI tests cannot drive.
                guard ProcessInfo.processInfo.arguments.contains("--uitesting"),
                      ProcessInfo.processInfo.arguments.contains("--subtitle-import-fixture"), media == nil else { return }
                do { (media, transcript) = try SubtitleImportUIFixture.files(); sourceLanguageCode = "en" }
                catch { errorMessage = error.interfaceText }
            }
            #endif
            .task { sourceLanguages = await SourceLanguage.availableForRussian() }
        }
    }

    @MainActor private func countWords() async {
        let key = previewKey
        wordError = nil
        guard let transcript else { wordPreview = nil; return }
        do {
            _ = try VocabularyTokenizer.language(sourceLanguageCode)
            let job = Task.detached { try VocabularyImportPreview.file(transcript) }
            let result = try await withTaskCancellationHandler(operation: { try await job.value }, onCancel: { job.cancel() })
            try Task.checkCancellation()
            guard key == previewKey else { return }
            wordPreview = result; wordPreviewKey = key
        } catch is CancellationError { }
        catch { if key == previewKey { wordError = error.interfaceText; wordPreview = nil } }
    }

    @MainActor private func importItem() async {
        guard let media, let transcript else { return }
        importing = true
        errorMessage = nil
        defer { importing = false }
        do {
            UserDefaults.standard.set(sourceLanguageCode, forKey: SourceLanguage.importKey)
            let language = try VocabularyTokenizer.language(sourceLanguageCode)
            let latest = try await Task.detached { try VocabularyImportPreview.file(transcript) }.value
            guard latest.fingerprint == wordPreview?.fingerprint else {
                wordPreview = latest; wordPreviewKey = previewKey
                throw ReadingVocabularyError.changed
            }
            let service = MediaImportService()
            let imported = try await service.importFiles(media: media, transcript: transcript)
            do { added(try await save(imported, reviewed: latest, language: language)) }
            catch { await service.discard(imported.id); throw error }
            await service.complete(imported.id)
            dismiss()
        } catch { limit = error as? LibraryLimit; errorMessage = error.interfaceText }
    }

    @MainActor private func save(_ imported: MediaImportService.Imported, reviewed: VocabularyImportPreview,
                                 language: String) async throws -> LearningItem {
        let committedWords = try await Task.detached { try VocabularyImportPreview(text: imported.document.text) }.value
        guard committedWords.fingerprint == reviewed.fingerprint else {
            wordPreview = committedWords; wordPreviewKey = previewKey
            throw ReadingVocabularyError.changed
        }
        let parts = splitIntoParts ? LearningPartPlanner.makeParts(segments: imported.document.segments, duration: imported.duration, targetDuration: Double(partMinutes * 60)) : []
        if splitIntoParts && parts.isEmpty {
            throw TranscriptParser.ParseError.invalid("Splitting needs a timed transcript and media longer than the selected part length.")
        }
        let item = LearningItem(id: imported.id, title: imported.title, mediaKind: imported.mediaKind,
                                mediaFilename: imported.mediaFilename, transcriptFilename: imported.transcriptFilename,
                                duration: imported.duration, segments: imported.document.segments, parts: parts,
                                sourceLanguageCode: language)
        item.readingVocabularyMigrationVersion = 1
        try await gate.claim(claimID)
        context.insert(item)
        do { try context.save() }
        catch { context.delete(item); throw error }
        return item
    }
}

#if DEBUG
enum SubtitleImportUIFixture {
    /// A text in Windows-1251, which the app does not read.
    static func brokenText() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: "broken-text-example.txt")
        try Data([0xCF, 0xF0, 0xE8, 0xE2, 0xE5, 0xF2]).write(to: url)
        return url
    }

    static func files() throws -> (URL, URL) {
        let directory = FileManager.default.temporaryDirectory
        let media = directory.appending(path: "subtitle-import-example.wav")
        let transcript = directory.appending(path: "subtitle-import-example.srt")
        let format = AVAudioFormat(standardFormatWithSampleRate: 8_000, channels: 1)!
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 16_000)!
        buffer.frameLength = buffer.frameCapacity
        do { let audio = try AVAudioFile(forWriting: media, settings: format.settings); try audio.write(from: buffer) }
        try Data("1\n00:00:00,000 --> 00:00:02,000\nAnna reads a story.\n".utf8).write(to: transcript)
        return (media, transcript)
    }
}
#endif
