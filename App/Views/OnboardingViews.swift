import SwiftUI

enum OnboardingStep: String, CaseIterable {
    case reading, synchronization, dictionary, practice
    var key: String { "onboarding.v1.\(rawValue)" }
    var title: String {
        switch self {
        case .reading: return "Your first phrase"
        case .synchronization: return "Read along with audio"
        case .dictionary: return "Your personal dictionary"
        case .practice: return "Practise your phrases"
        }
    }
    var message: String {
        switch self {
        case .reading: return "Tap a word, tap neighbouring words to build a phrase, then choose Add to Dictionary or Explain. Text without synchronization works too."
        case .synchronization: return "Text follows the recording. Scrolling or selecting pauses following; tap Follow audio to return to the current passage. Selecting text also pauses playback."
        case .dictionary: return "Phrases you save while reading appear here. Add or check a Russian translation, then start a practice round. Studied words from reading and card learning levels are tracked separately."
        case .practice: return "Preview your phrases, then recall their original text from the translation. Check your answer and choose Right or Wrong. You can undo an answer for three seconds. Cards need a ready translation and may have a waiting period before the next round."
        }
    }
}

enum OnboardingPreferences {
    static let enabledKey = "onboarding.enabled"
    static let skippedKey = "onboarding.skipped"
    static let generationKey = "onboarding.generation"
    static func reset(_ defaults: UserDefaults = .standard) {
        for step in OnboardingStep.allCases { defaults.removeObject(forKey: step.key) }
        for stage in GuidedTour.Stage.allCases { defaults.removeObject(forKey: stage.key) }
        defaults.removeObject(forKey: skippedKey)
        defaults.set(defaults.integer(forKey: generationKey) + 1, forKey: generationKey)
    }
}

/// Native anchored popover. A step is completed only by an explicit action.
struct OnboardingTip: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let step: OnboardingStep
    var allowed = true
    @AppStorage(OnboardingPreferences.enabledKey) private var enabled = true
    @AppStorage(OnboardingPreferences.skippedKey) private var skipped = false
    @AppStorage(OnboardingPreferences.generationKey) private var generation = 0
    @State private var presented = false
    @State private var completed = false
    @State private var visible = false
    @State private var showsSkipNote = false
    private var testAllowsTips: Bool {
        !LaunchArguments.contains("--uitesting") || LaunchArguments.contains("--onboarding-fixture")
    }

    var body: some View {
        Group {
            if enabled && !skipped && !completed && allowed && testAllowsTips {
                Button(AppLanguage.text(step.title), systemImage: "lightbulb") { presented = true }
                    .font(.subheadline).padding(8)
                    .accessibilityIdentifier("onboarding.\(step.rawValue)")
                    .popover(isPresented: $presented) {
                        Group {
                            if typeSize.isAccessibilitySize {
                                ScrollView { tipContent }.frame(maxHeight: 500)
                            } else {
                                tipContent
                            }
                        }
                        .frame(idealWidth: 320, maxWidth: 380)
                        .presentationCompactAdaptation(.popover)
                    }
            } else if showsSkipNote {
                Color.clear.frame(height: 0).tutorialSkipNote(isPresented: $showsSkipNote)
            }
        }
        .onAppear { visible = true; refresh() }
        .onChange(of: generation) { _, _ in refresh() }
        .onChange(of: allowed) { _, value in if !value { presented = false } }
        .onDisappear { visible = false; presented = false }
    }

    private var tipContent: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(AppLanguage.text(step.title)).font(.headline)
            Text(AppLanguage.text(step.message)).fixedSize(horizontal: false, vertical: true)
            Button("Got it") {
                UserDefaults.standard.set(true, forKey: step.key)
                completed = true; presented = false
            }
            .accessibilityIdentifier("onboarding.got-it")
            Button("Skip tutorial") {
                skipped = true; presented = false
                Task {
                    // The popover closes first: UIKit refuses an alert over it.
                    try? await Task.sleep(for: .milliseconds(700))
                    showsSkipNote = true
                }
            }
                .foregroundStyle(Theme.textSecondary)
        }.padding(24)
    }

    private func refresh() {
        completed = UserDefaults.standard.bool(forKey: step.key)
        presented = visible && enabled && !skipped && !completed && allowed && testAllowsTips
    }
}

extension View {
    /// Skipping hides every tip, so it says how to bring them back.
    func tutorialSkipNote(isPresented: Binding<Bool>) -> some View {
        alert("Tutorial skipped", isPresented: isPresented) {
            Button("OK") {}
        } message: {
            Text("To take it again, tap Reset tips in Settings → Help and tutorial, or Show tutorial in the ⋮ menu of an open book from the catalog.")
        }
    }
}

struct OnboardingHelpSection: View {
    @AppStorage(OnboardingPreferences.enabledKey) private var enabled = true
    @State private var reset = false
    var body: some View {
        Section("Help and tutorial") {
            NavigationLink("Quick guide") { OnboardingGuideView() }
            Toggle("Show tips", isOn: $enabled)
            Button("Reset tips") { OnboardingPreferences.reset(); reset = true }
                .accessibilityIdentifier("settings.reset-tips")
            if reset { Text(AppLanguage.text(enabled ? "Tips will appear next time you open the relevant screens." : "Tips reset. Enable Show tips to see them again.")).font(.caption) }
        }
    }
}

struct OnboardingGuideView: View {
    var body: some View {
        List {
            Section("Start with any book") {
                Text("Add a recording together with its text, only a TXT, or only an audio file. You can read with text alone or listen with audio alone.")
                Text("Use the ⋮ menu of your own book to add missing files or replace current ones. They work independently; for text that follows the recording, add a new book with + → Audio and text.")
            }
            ForEach(OnboardingStep.allCases, id: \.rawValue) { step in Section(AppLanguage.text(step.title)) { Text(AppLanguage.text(step.message)) } }
            Section("Translation") {
                Text("Ordinary translation into Russian uses Apple language packs. A first request may require downloading them. Cloud contextual analysis is optional, requires signing in to your account and sends the selected phrase and limited context through our backend to OpenAI.")
            }
            Section("Your data") {
                Text("This device keeps your books, dictionary and reading history. Use Settings → Library backup to keep cards, studied words, reading positions and settings. Backups do not contain book text or recordings: import your book files separately before restoring on another device. Older dictionary JSON files contain cards and studied words but no book positions.")
            }
        }
        .navigationTitle("Quick guide")
    }
}
