import SwiftUI

/// The reader's top bar is one row: back, title and a single "Aa" menu for how
/// the page looks — text size, layout, new-word marks and the parallel text
/// (automatic sentence translations). Readers without a translation coordinator get text size only.
struct ReaderDisplayMenu: View {
    var translation: BookAutoTranslationCoordinator?
    /// The width of the text; two columns are offered only where they fit.
    var readerWidth: CGFloat = 0
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @AppStorage("reader.font-scale") private var scale = 1.0
    @AppStorage("reader.highlight-new-words") private var highlights = true
    @AppStorage("reader.text-layout") private var layout = ReaderTextLayout.pages.rawValue
    @AppStorage(ParallelTextSettings.onlyNewWordsKey) private var onlyNewWords = true
    @AppStorage(ParallelTextSettings.audioFirstKey) private var audioFirst = false
    @AppStorage(ParallelTextSettings.prefetchKey) private var prefetch = false

    private struct Shown: Equatable {
        let scale: Double
        let highlights: Bool
        let layout: String
        /// nil where there is no parallel text.
        let parallelText: ParallelTextMode?
        let readerWidth: CGFloat
        let phoneOnItsSide: Bool
        let onlyNewWords: Bool
        let audioFirst: Bool
        let prefetch: Bool
        func drawn(_ mode: ParallelTextMode) -> ParallelTextMode { mode.effective(forWidth: readerWidth, phoneOnItsSide: phoneOnItsSide) }
        var pagesLayout: Bool { layout == ReaderTextLayout.pages.rawValue }
    }

    var body: some View {
        StableMenu(shown: Shown(scale: scale, highlights: highlights, layout: layout, parallelText: translation?.mode,
                                readerWidth: readerWidth, phoneOnItsSide: verticalSizeClass == .compact, onlyNewWords: onlyNewWords, audioFirst: audioFirst, prefetch: prefetch)) { shown in
            Section("Text size") {
                // One row of icons: with a row for each button the groups below were off the screen.
                ControlGroup {
                    Button("Smaller text", systemImage: "textformat.size.smaller") { scale = max(0.75, scale - 0.125) }
                        .disabled(shown.scale <= 0.75)
                    Button("Larger text", systemImage: "textformat.size.larger") { scale = min(1.75, scale + 0.125) }
                        .disabled(shown.scale >= 1.75)
                    Button("Default text size", systemImage: "textformat") { scale = 1 }
                }
                .controlGroupStyle(.compactMenu)
            }
            if let translation {
                // Rows with a check mark, not an inline Picker: a menu drops the title of the section a Picker stands in.
                Section("Text layout") {
                    ForEach(ReaderTextLayout.allCases, id: \.rawValue) { value in
                        Toggle(AppLanguage.text(value.title), systemImage: value == .pages ? "book.pages" : "text.alignleft",
                               isOn: choice(shown.layout == value.rawValue) { layout = value.rawValue })
                            .accessibilityIdentifier("reader.layout.\(value.rawValue)")
                    }
                }
                Section {
                    Toggle("Highlight new words", systemImage: "highlighter", isOn: $highlights)
                        .accessibilityIdentifier("reader.new-words")
                }
                Section {
                    ForEach(ParallelTextMode.allCases, id: \.self) { mode in
                        // The check mark is on what the page shows, which on a phone depends on how it is held.
                        let fits = shown.drawn(mode) == mode
                        Toggle(isOn: choice(shown.parallelText.map(shown.drawn) == mode) { translation.setMode(mode) }) {
                            row(mode.title, fits ? mode.explanation : mode == .columns ? "Turn the phone on its side" : "Hold the phone upright",
                                mode.systemImage)
                        }
                        .disabled(!fits)
                        .accessibilityIdentifier("reader.parallel-text.\(mode.rawValue)")
                    }
                } header: {
                    Text(AppLanguage.text(shown.pagesLayout ? "Parallel text" : "Parallel text: only with Book pages"))
                }
                .disabled(!shown.pagesLayout)
                Section("Parallel text options") {
                    Toggle(isOn: $onlyNewWords) {
                        row("Only sentences with new words", "Uses fewer requests", "sparkles")
                    }
                    .accessibilityIdentifier("reader.parallel-text.only-new-words")
                    Toggle(isOn: $audioFirst) {
                        row("Audio first", "The translation follows the narrator", "waveform")
                    }
                    .accessibilityIdentifier("reader.parallel-text.audio-first")
                    Toggle(isOn: $prefetch) {
                        row("Translate ahead", "Next 3 pages, Wi‑Fi only", "arrow.right.doc.on.clipboard")
                    }
                    .accessibilityIdentifier("reader.parallel-text.prefetch")
                }
                .disabled(!shown.pagesLayout)
            }
        } title: {
            Text(verbatim: "Aa").font(Theme.serif(.title3, weight: .medium))
                .frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel("Reading options")
        .accessibilityValue(scale.formatted(.percent.precision(.fractionLength(0))))
        .accessibilityIdentifier("reader.options")
        .onChange(of: onlyNewWords) { _, _ in pushOptions() }
        .onChange(of: audioFirst) { _, _ in pushOptions() }
        .onChange(of: prefetch) { _, _ in pushOptions() }
    }

    /// One of several rows: a tap on the chosen one leaves it chosen.
    private func choice(_ chosen: Bool, choose: @escaping () -> Void) -> Binding<Bool> {
        Binding(get: { chosen }, set: { _ in choose() })
    }

    /// The second text is the line under the name. A menu shows it only when the texts stand side by side, not inside a Label.
    @ViewBuilder private func row(_ title: String, _ explanation: String, _ systemImage: String) -> some View {
        Text(AppLanguage.text(title))
        Text(AppLanguage.text(explanation))
        Image(systemName: systemImage)
    }

    private func pushOptions() {
        translation?.setOptions(.init(onlyNewWords: onlyNewWords, audioFirst: audioFirst, prefetch: prefetch))
    }
}

/// A spinner beside the "Aa" menu while the visible page is being translated.
struct ReaderTranslationProgress: View {
    let coordinator: BookAutoTranslationCoordinator

    var body: some View {
        if coordinator.pendingCount > 0 {
            ProgressView().controlSize(.small)
                .frame(minWidth: 28, minHeight: 44)
                .accessibilityLabel("Translating page…")
        }
    }
}

/// Translation state that is not a control: an error strip with Retry (rare, so
/// it may push the text down), the line about used-up requests, the blocked-turn alert, and leaving the
/// page-only translation when the layout changes.
struct ReaderTranslationStatus: View {
    @Bindable var coordinator: BookAutoTranslationCoordinator
    @AppStorage("reader.text-layout") private var layout = ReaderTextLayout.pages.rawValue
    @State private var premium = PremiumModel.shared
    @State private var offer: LibraryLimit?
    @Environment(\.dynamicTypeSize) private var typeSize

    /// At the largest text sizes a button beside the message would leave it a word or two.
    private var row: AnyLayout {
        typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout())
    }
    private func lines(_ count: Int) -> Int? { typeSize.isAccessibilitySize ? nil : count }

    var body: some View {
        VStack(spacing: 0) {
            if let limit = coordinator.limitReached {
                // One line in place of the translations the page lacks. "Retry" would only be refused again.
                row {
                    Text(AppLanguage.text(limit.userMessage)).font(.caption).lineLimit(lines(3))
                        .accessibilityIdentifier("reader.translation-limit")
                    if !typeSize.isAccessibilitySize { Spacer(minLength: 4) }
                    // The learner did not ask for this page, so the Premium page waits for the button. With Premium bought, the
                    // answer of the backend starts the translation again by itself.
                    if limit.needsPremium, premium.offered, !premium.premium {
                        Button("Get Premium", systemImage: "checkmark.seal") { offer = .modelRequests }
                            .font(.caption).frame(minHeight: 44)
                            .accessibilityIdentifier("reader.translation-limit.premium")
                    }
                }
                .padding(.horizontal, 16)
                .frame(minHeight: 44)
                Divider()
            } else if let setup = coordinator.setupError {
                // Without an account or the consent every attempt fails: the same ways out as beside "Explain".
                VStack(alignment: .leading, spacing: 4) {
                    Text(AppLanguage.text(setup.userMessage)).font(.caption).fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("reader.translation-setup.message")
                    TranslationSetupButton(error: setup, identifier: "reader.translation-setup") { coordinator.retry() }
                        .font(.caption).frame(minHeight: 44)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 16).padding(.top, 6)
                Divider()
            } else if let error = coordinator.errorMessage {
                HStack {
                    Text(AppLanguage.text(error)).font(.caption).lineLimit(2)
                    Spacer(minLength: 4)
                    Button("Retry", systemImage: "arrow.clockwise") { coordinator.retry() }
                        .labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44)
                        .accessibilityIdentifier("reader.retry-auto-translation")
                }
                .padding(.horizontal, 16)
                Divider()
            }
        }
        .onChange(of: layout) { _, value in
            if value != ReaderTextLayout.pages.rawValue { coordinator.leavePages() }
        }
        .onAppear {
            if layout != ReaderTextLayout.pages.rawValue { coordinator.leavePages() }
        }
        .libraryLimitSheet($offer)
        // A new month, a purchase: the account has requests again.
        .onChange(of: premium.allowance) { _, allowance in coordinator.accountAnswered(allowance) }
        .alert("Translations in progress", isPresented: $coordinator.showBlockedPopup) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Translations are still running. Wait until they finish or turn off Auto translate to turn the page.")
        }
    }
}
