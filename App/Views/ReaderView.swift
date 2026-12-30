import SwiftUI
import SwiftData
import AVKit

struct ReaderView: View {
    let item: LearningItem
    var body: some View {
        if let videoID = item.youtubeVideoID { YouTubeReaderView(item: item, videoID: videoID) }
        else { LocalReaderView(item: item) }
    }
}

private struct LocalReaderView: View {
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Environment(\.modelContext) private var context
    @Environment(\.scenePhase) private var scenePhase
    @Environment(DictionaryTranslationCoordinator.self) private var translationCoordinator
    let item: LearningItem
    @State private var playback = PlaybackController()
    @State private var following = true
    @State private var scrubbing = false
    @State private var scrubPosition = 0.0
    @State private var message: String?
    @State private var chapterPicker: ChapterPickerSnapshot?
    @State private var selectedPart = 0
    @State private var manualChapterGeneration = 0
    @State private var sourceLanguages = [SourceLanguage.polish]
    @State private var selection = ReaderSelectionModel()
    @State private var followGeneration = 0
    @State private var autoTranslation = BookAutoTranslationCoordinator()
    @State private var openedRevision = ""
    @State private var selecting = false
    @State private var tour = GuidedTour()

    private var currentPart: LearningPart? { item.parts.indices.contains(selectedPart) ? item.parts[selectedPart] : nil }
    @State private var document: TranscriptDocument?
    @State private var preparedPart: Int?

    private var lowerBound: Double { currentPart?.start ?? 0 }
    private var upperBound: Double { currentPart?.end ?? item.duration }
    private var displayedLanguages: [SourceLanguage] {
        sourceLanguages.contains(where: { $0.code == item.sourceLanguageCode })
            ? sourceLanguages
            : [.init(code: item.sourceLanguageCode, name: SourceLanguage.name(for: item.sourceLanguageCode))] + sourceLanguages
    }

    private struct LanguageMenu: Equatable {
        let codes: [String]
        let selected: String
    }

    /// On its side the phone is low: a player of several rows left no room for a page of large text.
    private var compactPlayer: Bool { verticalSizeClass == .compact }

    var body: some View {
        VStack(spacing: 0) {
            if item.mediaKind == "video" {
                VideoPlayer(player: playback.player).frame(height: compactPlayer ? 100 : 200)
            }
            if item.hasAudio && item.hasText && item.segments.first?.start == nil {
                Text("This transcript has no timestamps. You can read and save phrases; synchronized scrolling requires SRT or WebVTT.")
                    .font(.caption).foregroundStyle(Theme.textSecondary).padding()
            }
            if item.hasText {
            if let document {
            VocabularyTranscriptView(document: document, language: item.sourceLanguageCode,
                               activeSegment: document.activeSegment(at: playback.position),
                               audioSegment: document.audioSegment(at: playback.position),
                               following: $following,
                               followGeneration: followGeneration,
                               onSelectionBegan: {
                playback.pause()
                following = false
                selecting = true
            }, onFollowAudio: followAudio,
                readingPlace: item.readingPlace,
                onReadingPlaceChanged: { item.readingPlace = $0 },
                item: item, sourceScope: currentPart.map { "part:\($0.id)" } ?? "main",
                autoTranslation: autoTranslation, selection: selection)
            .id(manualChapterGeneration)
            .tourStep(.text, attachment: .point(UnitPoint(x: 0.5, y: 0.12)))
            } else { ProgressView("Loading transcript…") }
            } else {
                ContentUnavailableView("Listen to your book", systemImage: "headphones", description: Text("Add text from the ⋮ menu to read and save phrases."))
            }
        }
        .background(Theme.background)
        .safeAreaInset(edge: .bottom) {
            Group {
                if item.hasAudio { playerBar } else { Color.clear.frame(height: 0) }
            }
            .readerSelectionDock(selection, makePreview: preview(for:))
        }
        .safeAreaInset(edge: .top) {
            VStack(spacing: 0) {
                if item.hasText { ReaderTranslationStatus(coordinator: autoTranslation) }
                OnboardingTip(step: .reading, allowed: !compactPlayer && item.hasText && !selecting && selection.selection == nil
                    && !tour.isRunning)
            }
        }
        .readingActivity(language: item.sourceLanguageCode, isPlaying: { playback.player.timeControlStatus == .playing })
        .navigationTitle(item.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                HStack(spacing: 8) {
                    ReaderTranslationProgress(coordinator: autoTranslation)
                    ReaderDisplayMenu(translation: item.hasText ? autoTranslation : nil)
                    ReadingActionsMenu(item: item, chapterScope: currentPart.map { .part($0.id) })
                    StableMenu(shown: LanguageMenu(codes: displayedLanguages.map(\.code), selected: item.sourceLanguageCode)) { shown in
                        ForEach(shown.codes, id: \.self) { code in
                            Button { changeLanguage(to: code) } label: {
                                if code == shown.selected { Label(SourceLanguage.name(for: code), systemImage: "checkmark") }
                                else { Text(SourceLanguage.name(for: code)) }
                            }
                        }
                    } title: { Label("Language", systemImage: "character.book.closed") }
                    .disabled(item.isSourceLanguageLocked)
                    .help(AppLanguage.text(item.isSourceLanguageLocked ? "The language is locked after marking a text read." : "Source language"))
                    BookResourceMenu(item: item, beforeUpdate: { savePosition(); playback.pause() },
                        showTutorial: item.isOwnBook ? nil : { selection.clear(); tour.restart() })
                }
                .tourSteps([.display, .complete] + (item.isOwnBook ? [] : [.resources]))
            }
        }
        .guidedTour(tour, selection: selection)
        .onAppear {
            autoTranslation.open(itemID: item.id)
            openedRevision = item.resourceRevision
            following = item.readingPlace == nil
            selectedPart = item.partIndex(containing: item.lastPosition)
            openCurrentPart()
        }
        .task { sourceLanguages = await SourceLanguage.availableForRussian() }
        .task(id: selectedPart) {
            guard preparedPart != selectedPart else { return }
            let partIndex = selectedPart
            let segments = item.segments
            let part = currentPart
            document = nil
            let worker = Task.detached(priority: .userInitiated) {
                guard let part else { return TranscriptDocument(segments: segments) }
                let indexed = segments.enumerated().filter {
                    ($0.element.end ?? -.infinity) > part.start && ($0.element.start ?? .infinity) < part.end
                }
                return TranscriptDocument(segments: indexed.map(\.element), sourceIndices: indexed.map(\.offset))
            }
            let value = await withTaskCancellationHandler(operation: { await worker.value }, onCancel: { worker.cancel() })
            guard !Task.isCancelled else { return }
            document = value
            preparedPart = partIndex
        }
        .sheet(item: $chapterPicker) { snapshot in
            ChapterPickerView(snapshot: snapshot) { id in
                if let index = item.parts.firstIndex(where: { $0.id.uuidString == id }) { switchToPart(index) }
            }
        }
        .onChange(of: playback.position) { _, position in
            guard openedRevision == item.resourceRevision, playback.player.currentItem != nil else { return }
            if abs(item.lastPosition - position) >= 5 {
                item.lastPosition = position
                updatePartPosition(position)
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { savePosition() }
        }
        .onDisappear { savePosition(); playback.close(); autoTranslation.close() }
        .alert("Dictionary", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK") { message = nil }
        } message: { Text(AppLanguage.text(message ?? "")) }
        .alert("Playback error", isPresented: Binding(get: { playback.errorMessage != nil }, set: { if !$0 { playback.errorMessage = nil } })) {
            Button("OK") { playback.errorMessage = nil }
        } message: { Text(AppLanguage.text(playback.errorMessage ?? "")) }
    }

    private var trackControls: some View {
        Group {
            if !item.parts.isEmpty {
                HStack {
                    Button(AppLanguage.format("Part %d of %d", selectedPart + 1, item.parts.count)) {
                        chapterPicker = .init(chapters: item.parts.enumerated().map { index, part in
                            .init(id: part.id.uuidString, title: AppLanguage.format("Part %d of %d", index + 1, item.parts.count), completed: part.isCompleted,
                                  duration: part.end - part.start)
                        }, selectedID: currentPart?.id.uuidString)
                    }
                    .accessibilityIdentifier("reader.choose-chapter")
                    .tourStep(.chapters)
                    Spacer()
                    PlaybackRateMenu(playback: playback).tourStep(.speed)
                }
            } else {
                HStack { Text("Audio").font(.subheadline.weight(.medium)); Spacer(); PlaybackRateMenu(playback: playback).tourStep(.speed) }
            }
        }
    }

    private var positionSlider: some View {
        Slider(value: Binding(get: { scrubbing ? scrubPosition : min(max(playback.position, lowerBound), upperBound) }, set: { scrubPosition = $0 }), in: lowerBound...max(upperBound, lowerBound + 0.01)) { editing in
            scrubbing = editing
            if !editing { playback.seek(to: scrubPosition); followAudio() }
        }.accessibilityLabel("Playback position").tourStep(.position)
    }

    private var transport: some View {
        NativeTransportControls(isPlaying: playback.isPlaying, back: {
            playback.seek(to: max(lowerBound, playback.position - 10)); followAudio()
        }, toggle: {
            let wasPlaying = playback.isPlaying
            playback.toggle()
            if !wasPlaying {
                let previous = item.lastPlayedAt
                item.lastPlayedAt = .now
                do { try context.save() }
                catch { item.lastPlayedAt = previous; message = error.interfaceText }
            }
            if playback.isPlaying { followAudio() }
        }, forward: {
            playback.seek(to: min(upperBound, playback.position + 10)); followAudio()
        })
        .tourStep(.play)
    }

    private var playerBar: some View {
        Group {
            if compactPlayer {
                HStack(spacing: 16) {
                    VStack(spacing: 0) {
                        trackControls
                        HStack {
                            Text(time(playback.position - lowerBound))
                            positionSlider
                            Text(time(upperBound - lowerBound))
                        }.font(.caption.monospacedDigit())
                    }
                    transport
                }
                .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            } else {
                VStack(spacing: 4) {
                    trackControls.dynamicTypeSize(...DynamicTypeSize.accessibility1)
                    positionSlider
                    HStack {
                        Text(time(playback.position - lowerBound))
                        Spacer()
                        Text(time(upperBound - lowerBound))
                    }
                    .font(.caption.monospacedDigit()).foregroundStyle(Theme.textSecondary)
                    transport
                }
            }
        }
        .font(.subheadline)
        .padding(compactPlayer ? 8 : 10)
        .nativeFloatingSurface()
        .padding(.horizontal, 16)
        .padding(.bottom, compactPlayer ? 0 : 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("reader.player")
    }
    private func time(_ value: Double) -> String {
        let seconds = Int(max(0, value))
        return String(format: "%d:%02d", seconds / 60, seconds % 60)
    }

    private func preview(for value: ReaderTextSelection) -> SelectionTranslationPreview? {
        guard let document, NSMaxRange(value.range) <= (document.text as NSString).length else { return nil }
        let normalized = DictionaryEntry.normalized(value.text)
        guard !normalized.isEmpty else { return nil }
        let absoluteSegment = value.segment.flatMap {
            document.sourceIndices.indices.contains($0) ? document.sourceIndices[$0] : nil
        }
        let audio = audioRange(for: value.range)
        var preview = SelectionTranslationPreview(
            selectedText: normalized, sourceLanguageCode: item.sourceLanguageCode,
            context: value.context, sourceItemID: item.id, sourceTitle: item.title,
            audioRange: audio, segmentIndex: absoluteSegment)
        if audio != nil {
            preview.phraseAudioRange = PhraseAudioTiming.sentenceRange(for: value.range, in: document, duration: item.duration)
        }
        return preview
    }

    private func audioRange(for selectionRange: NSRange) -> ClosedRange<Double>? {
        guard let document else { return nil }
        return PhraseAudioTiming.range(for: selectionRange, in: document, duration: item.duration)
    }

    private func openCurrentPart() {
        guard item.hasAudio else { return }
        let range = currentPart.map { $0.start...$0.end }
        playback.open(url: MediaImportService.directory(for: item.id).appending(path: item.mediaFilename), position: currentPart?.lastPosition ?? item.lastPosition, range: range)
        playback.mediaTitle = item.title
    }

    private func switchToPart(_ index: Int) {
        savePosition()
        playback.close()
        selectedPart = index
        item.parts[index].lastPosition = item.parts[index].start
        manualChapterGeneration += 1
        followAudio()
        openCurrentPart()
        savePosition()
    }

    /// The text returns to the audio, and the place left away from it is no longer where the book opens.
    private func followAudio() {
        if item.segments.first?.start != nil { item.readingPlace = nil }
        followGeneration += 1
        following = true
    }

    private func updatePartPosition(_ position: Double) {
        guard item.parts.indices.contains(selectedPart) else { return }
        item.parts[selectedPart].lastPosition = position
    }

    private func savePosition() {
        guard openedRevision == item.resourceRevision else { return }
        if item.hasAudio && playback.player.currentItem != nil {
            item.lastPosition = playback.position
            updatePartPosition(playback.position)
        }
        try? context.save()
    }

    private func changeLanguage(to code: String) {
        guard !item.isSourceLanguageLocked, code != item.sourceLanguageCode else { return }
        let itemID = item.id
        let oldLanguage = item.sourceLanguageCode
        var snapshots: [(DictionaryEntry, DictionaryEntryRollbackSnapshot)] = []
        do {
            if context.hasChanges { try context.save() }
            let entries = try context.fetch(FetchDescriptor<DictionaryEntry>()).filter { ($0.localSourceItemID ?? $0.sourceItemID) == itemID }
            snapshots = entries.map { ($0, DictionaryEntryRollbackSnapshot($0)) }
            item.sourceLanguageCode = code
            for entry in entries {
                translationCoordinator.cancel(entry.id)
                entry.sourceLanguageCode = code
                entry.translationRevision += 1
                entry.invalidateGeneratedContextAnalysis()
                if entry.translationOrigin == .apple || entry.translationOrigin == .openAI || entry.translationOrigin == nil {
                    entry.translationText = nil
                    entry.translationOrigin = nil
                    entry.translationStatus = .pending
                    entry.translationErrorCode = nil
                }
            }
            try context.save()
            for entry in entries where !entry.hasTranslation { translationCoordinator.enqueue(entry, context: context) }
        } catch {
            context.rollback()
            item.sourceLanguageCode = oldLanguage
            for (entry, snapshot) in snapshots { snapshot.restore(entry) }
            message = error.interfaceText
        }
    }
}
