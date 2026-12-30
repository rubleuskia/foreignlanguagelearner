import SwiftUI

/// The reader's top bar is one row: back, title and a single "Aa" menu for how
/// the page looks — text size, layout, new-word marks and the parallel text
/// (automatic sentence translations). Readers without a translation coordinator get text size only.
struct ReaderDisplayMenu: View {
    var translation: BookAutoTranslationCoordinator?
    /// The width of the text; two columns are offered only where they fit.
    var readerWidth: CGFloat = 0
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
        let onlyNewWords: Bool
        let audioFirst: Bool
        let prefetch: Bool
        var pagesLayout: Bool { layout == ReaderTextLayout.pages.rawValue }
    }

    var body: some View {
        StableMenu(shown: Shown(scale: scale, highlights: highlights, layout: layout, parallelText: translation?.mode,
                                readerWidth: readerWidth, onlyNewWords: onlyNewWords, audioFirst: audioFirst, prefetch: prefetch)) { shown in
            Section("Text size") {
                Button("Smaller text", systemImage: "textformat.size.smaller") { scale = max(0.75, scale - 0.125) }
                    .disabled(shown.scale <= 0.75)
                Button("Larger text", systemImage: "textformat.size.larger") { scale = min(1.75, scale + 0.125) }
                    .disabled(shown.scale >= 1.75)
                Button("Default text size", systemImage: "textformat") { scale = 1 }
            }
            if let translation {
                Section {
                    Picker("Text layout", selection: $layout) {
                        ForEach(ReaderTextLayout.allCases, id: \.rawValue) { value in
                            Label(AppLanguage.text(value.title),
                                  systemImage: value == .pages ? "book.pages" : "text.alignleft")
                                .tag(value.rawValue)
                                .accessibilityIdentifier("reader.layout.\(value.rawValue)")
                        }
                    }
                    .pickerStyle(.inline)
                }
                Section {
                    Toggle("New words", systemImage: "highlighter", isOn: $highlights)
                        .accessibilityIdentifier("reader.new-words")
                }
                Section {
                    Picker("Parallel text", selection: Binding(get: { shown.parallelText ?? translation.mode }, set: { translation.setMode($0) })) {
                        ForEach(ParallelTextMode.allCases, id: \.self) { mode in
                            Label(AppLanguage.text(mode.title), systemImage: mode.systemImage)
                                .tag(mode)
                                .selectionDisabled(mode.effective(forWidth: shown.readerWidth) != mode)
                                .accessibilityIdentifier("reader.parallel-text.\(mode.rawValue)")
                        }
                    }
                    .pickerStyle(.inline)
                    .disabled(!shown.pagesLayout)
                } header: {
                    Text("Parallel text")
                }
                Section {
                    Toggle("Only sentences with new words", systemImage: "sparkles", isOn: $onlyNewWords)
                        .accessibilityIdentifier("reader.parallel-text.only-new-words")
                    Toggle("Audio first", systemImage: "waveform", isOn: $audioFirst)
                        .accessibilityIdentifier("reader.parallel-text.audio-first")
                    Toggle(isOn: $prefetch) {
                        Label {
                            Text("Translate ahead")
                            Text("Next 3 pages, Wi‑Fi only")
                        } icon: { Image(systemName: "arrow.right.doc.on.clipboard") }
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
