import SwiftUI

/// One highlighted control of the tutorial. Steps are shown as native popovers anchored to the control itself,
/// so toolbar menus, the player and the selection dock are pointed at directly.
enum TourStep: String, CaseIterable {
    // Reader stage: the player, the toolbar, then the text.
    case play, position, chapters, speed, display, complete, resources, text
    // Selection stage: the dock that appears after tapping a word.
    case add, explain, listen, sentence, copy, close

    /// Steps of one group share a single popover whose content changes. Toolbar items need this: a popover
    /// from a neighbouring toolbar item is refused right after another one closes.
    var group: String {
        switch self {
        case .display, .complete, .resources: "toolbar"
        default: rawValue
        }
    }

    var title: String {
        switch self {
        case .play: "Play and follow the voice"
        case .position: "Move through the chapter"
        case .chapters: "Chapters"
        case .speed: "Playback speed"
        case .display: "Text size and translation"
        case .complete: "Mark as read"
        case .resources: "Book files"
        case .text: "Now tap a word"
        case .add: "Save to your dictionary"
        case .explain: "Explain in context"
        case .listen: "Listen to the phrase"
        case .sentence: "Translate the sentence"
        case .copy: "Copy"
        case .close: "Clear the selection"
        }
    }

    var message: String {
        switch self {
        case .play: "Play or pause the narration and jump 10 seconds back or forward. The text follows the recording; scrolling or selecting pauses following, and Follow audio brings you back."
        case .position: "Drag the slider to any moment of the current chapter."
        case .chapters: "Open the list of chapters to jump to another one. Finished chapters are marked."
        case .speed: "Slow the narration down while you learn, or speed it up later."
        case .display: "The Aa button at the top: make the text larger or smaller, change the layout and turn on automatic translation."
        case .complete: "The ✓ button at the top: when you finish a chapter or the whole book, mark it read and its new words count as studied."
        case .resources: "The ⋮ button at the top: add or replace the book's text, audio or synchronization, and update phrase audio."
        case .text: "Tap any word in the text. Tap neighbouring words to build a phrase. We will show you what you can do with it."
        case .add: "Save the word or phrase with its translation and context. Your phrases appear in Dictionary for practice."
        case .explain: "Get a translation that takes the surrounding text into account, with grammar notes."
        case .listen: "Hear exactly this phrase from the recording."
        case .sentence: "Translate the whole sentence around your selection."
        case .copy: "Copy the selected text."
        case .close: "Close the panel when you are done and keep reading."
        }
    }
}

@MainActor @Observable final class GuidedTour {
    enum Stage: String, CaseIterable {
        case reader, selection
        var steps: [TourStep] {
            switch self {
            case .reader: [.play, .position, .chapters, .speed, .display, .complete, .resources, .text]
            case .selection: [.add, .explain, .listen, .sentence, .copy, .close]
            }
        }
        var key: String { "onboarding.tour.\(rawValue).v1" }
    }

    /// The free book the empty library leads to. The tour starts by itself only in it; "Show tutorial" runs it in any book.
    static let bookID = "carroll-alicja-w-krainie-czarow"
    private static let stepDelay = Duration.milliseconds(700)

    private(set) var current: TourStep?
    private(set) var stage: Stage?
    /// Asked for from the reader's menu: it runs in any book, whatever was completed, skipped or turned off before.
    private(set) var isRequested = false
    /// Skipping says where the tutorial can be found again.
    var showsSkipNote = false
    private var present: Set<TourStep> = []
    private var advancing: Task<Void, Never>?
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    var isRunning: Bool { stage != nil }

    func isCompleted(_ stage: Stage) -> Bool { defaults.bool(forKey: stage.key) }

    var isAllowed: Bool {
        let enabled = defaults.object(forKey: OnboardingPreferences.enabledKey) as? Bool ?? true
        let testAllowed = !LaunchArguments.contains("--uitesting")
            || LaunchArguments.contains("--onboarding-fixture")
        return enabled && !defaults.bool(forKey: OnboardingPreferences.skippedKey) && testAllowed
    }

    /// Visible steps register themselves: a control that is absent (no phrase audio, no sentence) is skipped.
    func register(_ step: TourStep, visible: Bool) {
        guard visible else { present.remove(step); return }
        let isFirst = present.isEmpty
        present.insert(step)
        // The layout took longer than the delay: the delay counts again, so that the other controls join this one.
        if isFirst, stage != nil, current == nil { show(after: nil, delay: Self.stepDelay) }
    }

    func start(_ stage: Stage) {
        guard self.stage == nil, isRequested || isAllowed, !isCompleted(stage) else { return }
        self.stage = stage
        show(after: nil, delay: Self.stepDelay)
    }

    /// "Show tutorial": both stages from the beginning.
    func restart() {
        cancel()
        for stage in Stage.allCases { defaults.removeObject(forKey: stage.key) }
        isRequested = true
        start(.reader)
    }

    var position: (index: Int, count: Int)? {
        guard let stage, let current else { return nil }
        let steps = stage.steps.filter { present.contains($0) || $0 == current }
        return steps.firstIndex(of: current).map { ($0 + 1, steps.count) }
    }

    var canGoBack: Bool { previous != nil }

    func next() { show(after: current, delay: Self.stepDelay) }

    func back() {
        guard let previous else { return }
        transition(to: previous)
    }

    /// Within one group the popover stays open and only its content changes.
    private func sameGroup(_ step: TourStep) -> Bool { current.map { $0.group == step.group } == true }

    /// Ends the whole tutorial, as Skip tutorial does for the single tips.
    func skipAll() {
        defaults.set(true, forKey: OnboardingPreferences.skippedKey)
        finish()
        isRequested = false
        advancing = Task { [weak self] in
            // The popover closes first: UIKit refuses an alert over it.
            try? await Task.sleep(for: Self.stepDelay)
            guard !Task.isCancelled else { return }
            self?.showsSkipNote = true
        }
    }

    func cancel() {
        advancing?.cancel(); advancing = nil
        current = nil; stage = nil
    }

    private var previous: TourStep? {
        guard let stage, let current, let index = stage.steps.firstIndex(of: current) else { return nil }
        return stage.steps[..<index].last { present.contains($0) }
    }

    /// The next visible step is chosen after the delay: on first appearance the controls register only after the
    /// reader's own onAppear. A stage with nothing registered yet is not finished: the first control starts it.
    private func show(after step: TourStep?, delay: Duration) {
        advancing?.cancel()
        if let stage, let step, let index = stage.steps.firstIndex(of: step) {
            // Done on the last visible step completes the stage at once: a word tapped right after it must
            // already find the reader stage finished, so the selection stage can start.
            guard let next = stage.steps[(index + 1)...].first(where: { present.contains($0) }) else { finish(); return }
            if sameGroup(next) { current = next; return }
        }
        current = nil
        advancing = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled, let self, let stage = self.stage else { return }
            let start = step.flatMap { stage.steps.firstIndex(of: $0).map { $0 + 1 } } ?? 0
            if let next = stage.steps[start...].first(where: { self.present.contains($0) }) { self.current = next }
            else if !self.present.isEmpty { self.finish() }
        }
    }

    /// One popover closes before the next one opens; presenting both at once is refused by UIKit.
    private func transition(to step: TourStep, delay: Duration = stepDelay) {
        advancing?.cancel()
        if sameGroup(step) { current = step; return }
        current = nil
        advancing = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled, let self, self.stage != nil else { return }
            self.current = step
        }
    }

    private func finish() {
        if let stage {
            defaults.set(true, forKey: stage.key)
            // The tour already covers the reading and synchronization tips.
            if stage == .reader {
                defaults.set(true, forKey: OnboardingStep.reading.key)
                defaults.set(true, forKey: OnboardingStep.synchronization.key)
            } else { isRequested = false }
        }
        cancel()
    }
}

private struct TourStepModifier: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let tour: GuidedTour
    let step: TourStep

    var body: some View {
        Group {
            if typeSize.isAccessibilitySize { ScrollView { content }.frame(maxHeight: 500) } else { content }
        }
        .frame(idealWidth: 320, maxWidth: 380)
        .presentationCompactAdaptation(.popover)
        .interactiveDismissDisabled()
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let position = tour.position {
                Text(AppLanguage.format("Step %d of %d", position.index, position.count))
                    .font(.caption).foregroundStyle(Theme.textSecondary)
            }
            Text(AppLanguage.text(step.title)).font(.headline)
            Text(AppLanguage.text(step.message)).fixedSize(horizontal: false, vertical: true)
            HStack {
                if tour.canGoBack {
                    Button("Back") { tour.back() }.accessibilityIdentifier("tour.back")
                }
                Spacer()
                Button(AppLanguage.text(tour.position.map { $0.index == $0.count } == true ? "Done" : "Next")) { tour.next() }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("tour.next")
            }
            Button("Skip tutorial") { tour.skipAll() }
                .font(.subheadline)
                .foregroundStyle(Theme.textSecondary)
                .accessibilityIdentifier("tour.skip")
        }
        .padding(20)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("tour.\(step.rawValue)")
    }
}

private struct TourAnchor: ViewModifier {
    @Environment(GuidedTour.self) private var tour: GuidedTour?
    let steps: [TourStep]
    var attachment: PopoverAttachmentAnchor = .rect(.bounds)

    func body(content: Content) -> some View {
        if let tour {
            content
                .onAppear { steps.forEach { tour.register($0, visible: true) } }
                .onDisappear { steps.forEach { tour.register($0, visible: false) } }
                .popover(isPresented: Binding(get: { tour.current.map(steps.contains) == true }, set: { _ in }),
                         attachmentAnchor: attachment) {
                    if let current = tour.current { TourStepModifier(tour: tour, step: current) }
                }
        } else {
            content
        }
    }
}

/// What every reader shares: the tour's stages follow the selection, and end with the screen.
private struct GuidedTourHost: ViewModifier {
    @Bindable var tour: GuidedTour
    let selection: ReaderSelectionModel
    let startsByItself: Bool

    func body(content: Content) -> some View {
        content
            .environment(tour)
            .onChange(of: selection.selection != nil) { _, selected in
                // The selection stage follows the reader stage: first tap a word, then learn the dock.
                if selected, startsByItself || tour.isRequested, tour.isCompleted(.reader) { tour.start(.selection) }
                if !selected, tour.stage == .selection { tour.cancel() }
            }
            .onAppear { if startsByItself { tour.start(.reader) } }
            .onDisappear { tour.cancel() }
            .tutorialSkipNote(isPresented: $tour.showsSkipNote)
    }
}

extension View {
    func guidedTour(_ tour: GuidedTour, selection: ReaderSelectionModel, startsByItself: Bool = false) -> some View {
        modifier(GuidedTourHost(tour: tour, selection: selection, startsByItself: startsByItself))
    }
    /// Marks this control as a step of the first-run tour, when a tour is in the environment.
    /// `attachment` places the popover: a control that fills the screen anchors it to a point near its top, so the
    /// popover opens below that point instead of being squeezed against the bottom edge.
    func tourStep(_ step: TourStep, attachment: PopoverAttachmentAnchor = .rect(.bounds)) -> some View {
        modifier(TourAnchor(steps: [step], attachment: attachment))
    }
    /// Several steps on one anchor, shown in one popover whose content changes.
    func tourSteps(_ steps: [TourStep], attachment: PopoverAttachmentAnchor = .rect(.bounds)) -> some View {
        modifier(TourAnchor(steps: steps, attachment: attachment))
    }
}
