import SwiftUI
import SwiftData

struct YouTubeReaderView: View {
    let item: LearningItem
    let videoID: String
    @Environment(\.modelContext) private var context
    @Environment(\.scenePhase) private var phase
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @State private var playback = YouTubePlayback()
    @State private var following = true
    @State private var followGeneration = 0
    @State private var selection = ReaderSelectionModel()
    @State private var videoWidth: CGFloat = 0
    @State private var tour = GuidedTour()

    init(item: LearningItem, videoID: String) {
        self.item = item
        self.videoID = videoID
        _playback = State(initialValue: YouTubePlayback(initialPosition: item.lastPosition))
        _following = State(initialValue: item.readingPlace == nil)
    }

    var body: some View {
        let document = TranscriptDocument(segments: item.segments)
        // On a phone on its side the video above the text would leave the text two lines and the selection dock none.
        // The same views change places, so a rotation does not restart the video.
        let beside = verticalSizeClass == .compact
        let layout = beside ? AnyLayout(HStackLayout(alignment: .top, spacing: 0)) : AnyLayout(VStackLayout(spacing: 0))
        layout {
            VStack(spacing: 0) {
                let height = beside ? videoWidth * 9 / 16 : 220
                YouTubePlayerView(videoID: videoID, start: item.lastPosition, playback: playback)
                    .frame(minHeight: beside ? (playback.isUnreachable ? 0 : min(height, 120)) : height, maxHeight: height)
                    .accessibilityIdentifier("youtube.player")
                if beside {
                    // On its side the phone is low: the message takes the height it needs and the video the rest, which is
                    // never less than a small picture while there is a video to play.
                    ViewThatFits(in: .vertical) {
                        message
                        ScrollView { message }
                    }
                    .layoutPriority(1)
                } else { message }
            }
            .frame(maxWidth: .infinity)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { videoWidth = $0 }
            VocabularyTranscriptView(document: document, language: item.sourceLanguageCode,
                activeSegment: document.activeSegment(at: playback.position),
                audioSegment: document.audioSegment(at: playback.position), following: $following,
                followGeneration: followGeneration,
                onSelectionBegan: { playback.pause(); following = false },
                onFollowAudio: { item.readingPlace = nil; following = true; followGeneration += 1 },
                readingPlace: item.readingPlace,
                onReadingPlaceChanged: { item.readingPlace = $0 }, selection: selection)
                .id(item.resourceRevision)
                .tourStep(.text, attachment: .point(UnitPoint(x: 0.5, y: 0.12)))
                .frame(maxWidth: .infinity)
                .safeAreaInset(edge: .bottom) {
                    Color.clear.frame(height: 0).readerSelectionDock(selection, makePreview: preview(for:))
                }
        }
        .background(Theme.background)
        .navigationTitle(item.title).navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                HStack(spacing: 8) {
                    HStack(spacing: 8) {
                        ReaderDisplayMenu()
                        ReadingActionsMenu(item: item, chapterScope: nil)
                    }
                    .tourSteps([.display, .complete])
                    YouTubeResourceMenu(item: item, showTutorial: { selection.clear(); tour.restart() })
                }
            }
        }
        .guidedTour(tour, selection: selection)
        .readingActivity(language: item.sourceLanguageCode, isPlaying: { playback.isPlaying })
        .onChange(of: playback.isPlaying) { _, playing in
            if playing { item.lastPlayedAt = .now; try? context.save() }
        }
        .onChange(of: playback.position) { _, position in
            if playback.hasReceivedPosition, abs(item.lastPosition - position) >= 5 {
                item.lastPosition = min(item.duration, position)
                try? context.save()
            }
        }
        .onChange(of: phase) { _, phase in if phase != .active { save(); playback.pause() } }
        .onChange(of: item.resourceRevision) { _, _ in
            selection.reset()
            following = true
        }
        .onDisappear { save(); playback.pause() }
    }

    /// Why the video does not play, and what to do about it.
    private var message: some View {
        VStack(spacing: 0) {
            if let error = playback.error { Text(AppLanguage.text(error)).font(.caption).foregroundStyle(.red).padding() }
            if playback.isUnreachable {
                VStack(spacing: 8) {
                    WholeWords(AppLanguage.text("The video needs an internet connection. The subtitles can be read without it."))
                        .font(.caption).foregroundStyle(Theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Button { playback.retry() } label: { WholeWords(AppLanguage.text("Retry")) }
                        .nativeSecondaryAction()
                        .accessibilityIdentifier("youtube.retry")
                }
                .padding(.horizontal).padding(.vertical, 8)
            }
            if playback.autoplayBlocked {
                Text("Tap Play in the video to continue from your saved position.")
                    .font(.caption).foregroundStyle(.secondary).padding()
            }
        }
    }

    private func preview(for value: ReaderTextSelection) -> SelectionTranslationPreview? {
        SelectionTranslationPreview(selectedText: DictionaryEntry.normalized(value.text),
                                    sourceLanguageCode: item.sourceLanguageCode, context: value.context,
                                    sourceItemID: item.id, sourceTitle: item.title,
                                    audioRange: nil, segmentIndex: value.segment)
    }

    private func save() {
        guard playback.hasReceivedPosition else { return }
        item.lastPosition = min(item.duration, playback.position)
        try? context.save()
    }
}
