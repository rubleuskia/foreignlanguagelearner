import SwiftUI

/// The reader's top bar is one row: back, title and a single "Aa" menu for how
/// the page looks — text size, layout, new-word marks and automatic sentence
/// translation. Readers without a translation coordinator get text size only.
struct ReaderDisplayMenu: View {
    var translation: BookAutoTranslationCoordinator?
    @AppStorage("reader.font-scale") private var scale = 1.0
    @AppStorage("reader.highlight-new-words") private var highlights = true
    @AppStorage("reader.text-layout") private var layout = ReaderTextLayout.pages.rawValue

    var body: some View {
        Menu {
            Section("Text size") {
                Button("Smaller text", systemImage: "textformat.size.smaller") { scale = max(0.75, scale - 0.125) }
                    .disabled(scale <= 0.75)
                Button("Larger text", systemImage: "textformat.size.larger") { scale = min(1.75, scale + 0.125) }
                    .disabled(scale >= 1.75)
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
                    Toggle("Auto translate", systemImage: "translate",
                           isOn: Binding(get: { translation.enabled }, set: { translation.setEnabled($0) }))
                        .disabled(layout != ReaderTextLayout.pages.rawValue)
                        .accessibilityIdentifier("reader.auto-translate")
                }
            }
        } label: {
            Text(verbatim: "Aa").font(Theme.serif(.title3, weight: .medium))
                .frame(minWidth: 44, minHeight: 44)
        }
        .accessibilityLabel("Reading options")
        .accessibilityValue(scale.formatted(.percent.precision(.fractionLength(0))))
        .accessibilityIdentifier("reader.options")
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
/// it may push the text down), the blocked-turn alert, and leaving the
/// page-only translation when the layout changes.
struct ReaderTranslationStatus: View {
    @Bindable var coordinator: BookAutoTranslationCoordinator
    @AppStorage("reader.text-layout") private var layout = ReaderTextLayout.pages.rawValue

    var body: some View {
        VStack(spacing: 0) {
            if let error = coordinator.errorMessage {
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
        .alert("Translations in progress", isPresented: $coordinator.showBlockedPopup) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Translations are still running. Wait until they finish or turn off Auto translate to turn the page.")
        }
    }
}
