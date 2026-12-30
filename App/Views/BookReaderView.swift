import SwiftData
import SwiftUI
import UniformTypeIdentifiers

struct BookReaderView: View {
    enum ReadingMode: String, CaseIterable, Identifiable {
        case track = "Track transcript"
        case full = "Full text"
        var id: String { rawValue }
    }

    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Environment(\.modelContext) private var context
    @Environment(ReadingVocabularyStore.self) private var vocabulary
    @Environment(\.scenePhase) private var scenePhase
    let item: LearningItem
    @State private var playback = BookPlaybackController()
    @State private var manualChapterGeneration = 0
    @State private var completionTask: Task<Void, Never>?
    @State private var chapterPicker: ChapterPickerSnapshot?
    @State private var mode: ReadingMode = .track
    @State private var following = true
    @State private var scrubbing = false
    @State private var scrubPosition = 0.0
    @State private var trackDocuments: [String: TranscriptDocument] = [:]
    @State private var fullDocument: TranscriptDocument?
    @State private var transcriptError: String?
    @State private var fullTextError: String?
    @State private var message: String?
    @State private var selection = ReaderSelectionModel()
    @State private var lastSavedPosition = 0.0
    @State private var followGeneration = 0
    @State private var autoTranslation = BookAutoTranslationCoordinator()
    @State private var choosingWordTimings = false
    @State private var updatingWordTimings = false
    @State private var openedRevision = ""
    @State private var selecting = false
    @State private var showAudioTip = false
    @State private var syncReport: SyncReport?
    /// The backend takes sync reports from operators only.
    @State private var reportsSync = false
    @State private var tour = GuidedTour()
    @State private var readerWidth: CGFloat = 0
    private var isTutorialBook: Bool { item.builtinLibraryID == GuidedTour.bookID && item.hasText }
    private let timingUpdates = WordTimingUpdateService()

    private var activeTrack: LearningTrack? { item.tracks.first { $0.id == playback.activeTrackID } }
    private var displayedDocument: TranscriptDocument? {
        switch mode {
        case .track: playback.activeTrackID.flatMap { trackDocuments[$0] }
        case .full: fullDocument
        }
    }

    private var sourceScope: String { mode == .full ? "full" : "track:\(playback.activeTrackID ?? "")" }

    /// On its side the phone is low: a player of several rows left no room for a page of large text.
    private var compactPlayer: Bool { verticalSizeClass == .compact }

    var body: some View {
        VStack(spacing: 0) {
            if !compactPlayer && item.hasText && activeTrack?.alignmentStatus.hasTimedTranscript != true {
                Text("Read and listen independently. Add synchronization from the ⋮ menu to follow the recording.")
                    .font(.caption).foregroundStyle(Theme.textSecondary).padding(.horizontal, 24).padding(.vertical, 8)
            }
            transcriptContent
                .tourSteps(item.hasText ? [.text] : [], attachment: .point(UnitPoint(x: 0.5, y: 0.12)))
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { readerWidth = $0 }
        .background(Theme.background)
        .safeAreaInset(edge: .bottom) { playerBar.readerSelectionDock(selection, makePreview: preview(for:)) }
        .safeAreaInset(edge: .top) {
            VStack(spacing: 0) {
                if item.hasText { ReaderTranslationStatus(coordinator: autoTranslation) }
                OnboardingTip(step: showAudioTip ? .synchronization : .reading,
                    allowed: !compactPlayer && item.hasText && !selecting && selection.selection == nil && !updatingWordTimings
                        && !tour.isRunning && !isTutorialBook)
                    .id(showAudioTip)
            }
        }
        .readingActivity(language: item.sourceLanguageCode, isPlaying: { playback.playback.player.timeControlStatus == .playing })
        .navigationTitle(item.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                HStack(spacing: 8) {
                    ReaderTranslationProgress(coordinator: autoTranslation)
                    ReaderDisplayMenu(translation: item.hasText ? autoTranslation : nil, readerWidth: readerWidth)
                    ReadingActionsMenu(item: item, chapterScope: activeTrack.map { .track($0.id) })
                    BookResourceMenu(item: item, beforeUpdate: { savePosition(); playback.pause() },
                        onUpdatePhraseAudio: { choosingWordTimings = true },
                        isUpdatingPhraseAudio: updatingWordTimings, showsReadingControls: false,
                        showTutorial: { selection.clear(); tour.restart() })
                }
                .tourSteps([.display, .complete, .resources])
            }
        }
        .guidedTour(tour, selection: selection, startsByItself: isTutorialBook)
        .fileImporter(isPresented: $choosingWordTimings, allowedContentTypes: [.zip]) { result in
            switch result {
            case .success(let url): updateWordTimings(from: url)
            case .failure(let error): message = error.interfaceText
            }
        }
        .onAppear {
            autoTranslation.open(itemID: item.id)
            openedRevision = item.resourceRevision
            let initial = item.tracks.first(where: { $0.id == item.lastTrackID }) ?? item.tracks.first
            mode = initial?.alignmentStatus.hasTimedTranscript == true ? .track : .full
            // The place the person left away from the audio comes back as it was; otherwise the text follows the audio.
            following = initial?.readingCharacterOffset == nil
            playback.open(item: item)
            playback.didFinishTrack = { id in completeTrack(id) }
        }
        .task { reportsSync = await AccountModel.shared.isOperator() }
        .task(id: transcriptTrack) { await loadTrackTranscript() }
        .task(id: item.transcriptFilename) { await loadFullText() }
        .onChange(of: playback.activeTrackID) { previous, current in
            scrubbing = false
            scrubPosition = playback.localPosition
            // Opening and closing the book are not chapter changes: the place left stays as it is.
            guard previous != nil, current != nil else { return }
            followAudio()
            savePosition()
            mode = activeTrack?.alignmentStatus.hasTimedTranscript == true ? .track : .full
            showAudioTip = false
        }
        .onChange(of: playback.localPosition) { _, value in
            if abs(value - lastSavedPosition) >= 5 { savePosition(); lastSavedPosition = value }
        }
        .onChange(of: playback.wantsToPlay) { _, value in
            if value && mode == .track { showAudioTip = true }
            if !value { savePosition() }
        }
        .onChange(of: scenePhase) { _, phase in if phase != .active { savePosition() } }
        .onDisappear { savePosition(); playback.close(); autoTranslation.close() }
        .sheet(item: $syncReport) { report in
            SyncReportSheet(report: report, onSent: { message = AppLanguage.text("Thank you! The sync report was sent for review.") })
        }
        .sheet(item: $chapterPicker) { snapshot in
            ChapterPickerView(snapshot: snapshot) { id in
                guard item.tracks.contains(where: { $0.id == id }) else { return }
                playback.chooseTrack(id, in: item)
                mode = activeTrack?.alignmentStatus.hasTimedTranscript == true ? .track : .full
                manualChapterGeneration += 1
                followAudio()
                savePosition()
            }
        }
        .alert("Book", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK") { message = nil }
        } message: { Text(AppLanguage.text(message ?? "")) }
        .alert("Playback error", isPresented: Binding(get: { playback.errorMessage != nil }, set: { if !$0 { playback.dismissError() } })) {
            Button("Retry") { playback.retry() }
            Button("Stop", role: .cancel) { playback.pause(); playback.dismissError() }
        } message: { Text(AppLanguage.text(playback.errorMessage ?? "")) }
    }

    @ViewBuilder private var transcriptContent: some View {
        if !item.hasText {
            ContentUnavailableView("Listen to your book", systemImage: "headphones",
                description: Text("Add text from the ⋮ menu to read and save phrases."))
        } else if mode == .track, activeTrack?.alignmentStatus == .untimed {
            ContentUnavailableView("No timed transcript for this track", systemImage: "text.badge.xmark",
                                   description: Text("Open Full text to read the book without synchronized timing."))
        } else if let document = displayedDocument {
            let trackID = mode == .track ? playback.activeTrackID : nil
            let scope = sourceScope
            VocabularyTranscriptView(document: document, language: item.sourceLanguageCode,
                               activeSegment: mode == .track ? document.activeSegment(at: playback.localPosition) : nil,
                               audioSegment: mode == .track ? document.audioSegment(at: playback.localPosition) : nil,
                               following: $following,
                               followGeneration: followGeneration,
                               onSelectionBegan: {
                playback.pause()
                following = false
                selecting = true
            },
                onFollowAudio: followAudio,
                readingPlace: mode == .full ? item.readingPlace : activeTrack?.readingCharacterOffset,
                onReadingPlaceChanged: { offset in
                    if mode == .full { item.readingPlace = offset }
                    else if let index = item.tracks.firstIndex(where: { $0.id == trackID }) {
                        item.tracks[index].readingCharacterOffset = offset
                    }
                },
                item: item, sourceScope: scope,
                // The text of the chapter just left still reacts to `following` before it goes away.
                isShown: { sourceScope == scope },
                autoTranslation: autoTranslation, selection: selection)
            .id(manualChapterGeneration)
        } else if let transcriptError = mode == .full ? fullTextError : transcriptError {
            ContentUnavailableView("Transcript unavailable", systemImage: "exclamationmark.triangle",
                                   description: Text(AppLanguage.text(transcriptError)))
        } else {
            ProgressView("Loading transcript…")
        }
    }

    /// The text returns to the audio, and the place left away from it is no longer where the chapter opens. After a seek only once
    /// the audio is there: before, the text would go to the page the audio is leaving, and parallel text would pay for it.
    private func followAudio() {
        if let index = item.tracks.firstIndex(where: { $0.id == playback.activeTrackID }),
           item.tracks[index].readingCharacterOffset != nil {
            item.tracks[index].readingCharacterOffset = nil
        }
        followGeneration += 1
        following = true
    }

    private var chapterButton: some View {
        Button {
            chapterPicker = .init(chapters: item.tracks.map {
                .init(id: $0.id, title: $0.title, completed: $0.isCompleted, duration: $0.duration)
            }, selectedID: playback.activeTrackID)
        } label: {
            Text(activeTrack?.title ?? AppLanguage.text("Track"))
                .lineLimit(1).frame(minHeight: 44)
        }
        .accessibilityIdentifier("reader.choose-chapter")
        .tourStep(.chapters)
    }

    private var positionSlider: some View {
        Slider(value: Binding(
            get: { scrubbing ? scrubPosition : playback.localPosition },
            set: { scrubPosition = $0 }
        ), in: 0...max(activeTrack?.duration ?? 0, 0.01)) { editing in
            scrubbing = editing
            if !editing { savePosition(); playback.seekLocal(scrubPosition, then: followAudio) }
        }
        .accessibilityLabel("Track playback position")
        .tourStep(.position)
    }

    private var transport: some View {
        NativeTransportControls(isPlaying: playback.wantsToPlay, back: {
            playback.seekLocal(playback.localPosition - 10, then: followAudio)
        }, toggle: {
            let wasPlaying = playback.wantsToPlay
            if !wasPlaying, let intro = narratorIntroductionEnd, playback.localPosition < 1 { playback.seekLocal(intro) }
            playback.toggle()
            if !wasPlaying {
                let previous = item.lastPlayedAt
                item.lastPlayedAt = .now
                do { try context.save() }
                catch { item.lastPlayedAt = previous; message = error.interfaceText }
            }
            if playback.wantsToPlay { followAudio() }
        }, forward: {
            playback.seekLocal(playback.localPosition + 10, then: followAudio)
        })
        .tourStep(.play)
    }

    /// Recordings often open with credits that the text does not contain (narrator, publisher): the first cue of
    /// Alicja w Krainie Czarów starts after 39 seconds. Play from the start of a chapter jumps to the first timed sentence, so the
    /// highlight appears at once instead of after a silent-looking wait.
    private var narratorIntroductionEnd: Double? {
        guard mode == .track, let document = displayedDocument,
              let first = document.segments.first(where: { $0.start != nil })?.start, first > 3 else { return nil }
        return first
    }

    /// "Out of sync here": shown while a timed transcript follows the audio; captures this moment before the sheet opens.
    @ViewBuilder private var syncReportButton: some View {
        if reportsSync, mode == .track, let track = activeTrack, track.alignmentStatus.hasTimedTranscript, let document = trackDocuments[track.id] {
            Button {
                let playing = playback.wantsToPlay
                let report = SyncReport.capture(item: item, track: track, document: document, position: playback.localPosition,
                    rate: Double(playback.playback.selectedRate.rawValue), playing: playing, mode: "track", client: SyncReport.currentClient())
                if playing { playback.pause() }
                syncReport = report
            } label: {
                Image(systemName: "exclamationmark.bubble").frame(minWidth: 44, minHeight: 44)
            }
            .accessibilityLabel("Report a sync issue")
            .accessibilityIdentifier("reader.report-sync")
        }
    }

    private var playerBar: some View {
        Group {
            if compactPlayer {
                HStack(spacing: 16) {
                    VStack(alignment: .leading, spacing: 0) {
                        chapterButton
                        HStack {
                            Text(time(scrubbing ? scrubPosition : playback.localPosition))
                            positionSlider
                            Text(time(activeTrack?.duration ?? 0))
                        }
                        .font(.caption.monospacedDigit())
                    }
                    transport
                    PlaybackRateMenu(playback: playback.playback, compact: true).tourStep(.speed)
                    syncReportButton
                }
                .dynamicTypeSize(...DynamicTypeSize.accessibility1)
            } else {
                VStack(spacing: 4) {
                    HStack {
                        chapterButton
                        Spacer()
                        syncReportButton
                        PlaybackRateMenu(playback: playback.playback).tourStep(.speed)
                    }
                    // One line of controls: any larger, the symbols leave the chapter's title two or three letters.
                    .dynamicTypeSize(...DynamicTypeSize.accessibility1)
                    positionSlider
                    HStack {
                        Text(time(scrubbing ? scrubPosition : playback.localPosition))
                        Spacer()
                        Text(time(activeTrack?.duration ?? 0))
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

    /// Built at action time from the current document; a selection from a
    /// document that has since changed is rejected rather than misaligned.
    private func preview(for value: ReaderTextSelection) -> SelectionTranslationPreview? {
        guard let document = displayedDocument,
              NSMaxRange(value.range) <= (document.text as NSString).length else {
            message = "The transcript changed. Select the text again."
            return nil
        }
        let trackID = mode == .track ? playback.activeTrackID : nil
        let audio = mode == .track ? audioRange(for: value.range, document: document) : nil
        var preview = SelectionTranslationPreview(
            selectedText: value.text, sourceLanguageCode: item.sourceLanguageCode,
            context: value.context, sourceItemID: item.id, sourceTitle: item.title,
            audioRange: audio, sourceTrackID: audio == nil ? nil : trackID,
            segmentIndex: mode == .track ? value.segment : nil)
        if audio != nil {
            preview.phraseAudioRange = PhraseAudioTiming.sentenceRange(
                for: value.range, in: document, duration: activeTrack?.duration ?? 0)
        }
        return preview
    }

    private func audioRange(for selectionRange: NSRange, document: TranscriptDocument) -> ClosedRange<Double>? {
        guard let track = activeTrack else { return nil }
        return PhraseAudioTiming.range(for: selectionRange, in: document, duration: track.duration)
    }

    /// Ignore playhead, reading place and completion changes when deciding whether a transcript needs loading.
    private var transcriptTrack: LearningTrack? {
        guard var track = activeTrack else { return nil }
        track.lastPosition = 0
        track.isCompleted = false
        track.readingCharacterOffset = nil
        return track
    }

    private func loadTrackTranscript() async {
        guard let track = transcriptTrack, track.alignmentStatus.hasTimedTranscript,
              trackDocuments[track.id] == nil, track.subtitleFilename != nil else { return }
        let directory = MediaImportService.directory(for: item.id)
        let worker = Task.detached(priority: .userInitiated) {
            try TrackTranscriptLoader.load(track: track, directory: directory)
        }
        do {
            let value = try await withTaskCancellationHandler(operation: { try await worker.value }, onCancel: { worker.cancel() })
            try Task.checkCancellation()
            trackDocuments[track.id] = value
            transcriptError = nil
        } catch is CancellationError { }
        catch {
            guard !Task.isCancelled else { return }
            transcriptError = error.interfaceText
        }
    }

    private func loadFullText() async {
        guard !item.transcriptFilename.isEmpty, fullDocument == nil else { return }
        let url = MediaImportService.directory(for: item.id).appending(path: item.transcriptFilename)
        let worker = Task.detached(priority: .userInitiated) {
            try TranscriptParser.parse(String(contentsOf: url, encoding: .utf8), extension: "txt")
        }
        do {
            let value = try await withTaskCancellationHandler(operation: { try await worker.value }, onCancel: { worker.cancel() })
            try Task.checkCancellation()
            fullDocument = value
            fullTextError = nil
        } catch is CancellationError { }
        catch {
            guard !Task.isCancelled else { return }
            fullTextError = error.interfaceText
        }
    }

    private func updateWordTimings(from url: URL) {
        updatingWordTimings = true
        let tracks = item.tracks
        let directory = MediaImportService.directory(for: item.id)
        Task {
            do {
                let prepared = try await timingUpdates.prepare(archiveURL: url, tracks: tracks, directory: directory)
                do {
                    let entries = try context.fetch(FetchDescriptor<DictionaryEntry>())
                    let updated = try WordTimingUpdateCommit.apply(prepared, to: item, entries: entries) { try context.save() }
                    trackDocuments.removeAll()
                    await loadTrackTranscript()
                    selection.reset()
                    message = AppLanguage.format("Phrase audio updated. Chapters: %d, saved phrases: %d. Words without usable timings still play their context.",
                                                 prepared.filenames.count, updated)
                } catch {
                    try? FileManager.default.removeItem(at: prepared.directory)
                    throw error
                }
            } catch {
                message = error.interfaceText
            }
            updatingWordTimings = false
        }
    }

    private func completeTrack(_ id: String) {
        savePosition()
        let previous = completionTask
        completionTask = Task {
            await previous?.value
            guard !ReadingVocabularyStore.completed(item, scope: .track(id)) else { return }
            do {
                let proposal = try await vocabulary.prepare(item: item, scope: .track(id))
                try await vocabulary.complete(proposal, context: context)
            } catch {
                message = AppLanguage.format("Could not mark chapter read: %@", error.interfaceText)
            }
        }
    }

    private func savePosition() {
        guard openedRevision == item.resourceRevision else { return }
        playback.snapshot(into: item)
        try? context.save()
    }

    private func time(_ value: Double) -> String {
        let seconds = Int(max(0, value))
        return String(format: "%d:%02d", seconds / 60, seconds % 60)
    }
}
