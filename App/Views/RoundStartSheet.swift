import SwiftData
import SwiftUI

/// How a practice session opens: a new round of a chosen size, or the saved unfinished round.
enum LearningLaunch: Hashable, Identifiable {
    case new(LearningRoundSelection, includeResting: Bool)
    case resume

    var id: String {
        switch self {
        case .new(let selection, let resting): "new-\(selection.rawValue)-\(resting)"
        case .resume: "resume"
        }
    }
}

/// A short sheet in place of the old setup form: usually one tap on Start is enough.
struct RoundStartSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Query private var storedEntries: [DictionaryEntry]
    @AppStorage(LearningRoundCheckpoint.key) private var savedRoundData = Data()
    let language: String
    let start: (LearningLaunch) -> Void
    @State private var selection: LearningRoundSelection = .ten
    @State private var includeResting = false

    private var entries: [DictionaryEntry] { SourceLanguage.entries(storedEntries, language: language) }
    private var available: [DictionaryEntry] { LearningRoundPool.entries(from: entries, ignoreCooldown: includeResting) }
    private var readyCount: Int { LearningRoundPool.availableCount(from: entries) }
    private var roundCount: Int { selection.count(available: available.count) }
    private var unfinished: LearningRoundState? {
        savedRoundData.isEmpty ? nil : LearningRoundCheckpoint.peek(language: language, entries: storedEntries)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Repetition")
                            .font(Theme.serif(.largeTitle))
                            .foregroundStyle(Theme.textPrimary)
                            .accessibilityAddTraits(.isHeader)
                        Text(summary)
                            .font(.subheadline)
                            .foregroundStyle(Theme.textSecondary)
                            .accessibilityIdentifier("practice.ready-count")
                    }
                    OnboardingTip(step: .practice, allowed: !entries.isEmpty)
                    if let unfinished {
                        Button { start(.resume) } label: {
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Unfinished round").foregroundStyle(Theme.textPrimary)
                                    Text(AppLanguage.format("%d of %d answered", unfinished.rightAttemptCount, unfinished.totalSelectedCount))
                                        .font(.subheadline).foregroundStyle(Theme.textSecondary)
                                }
                                Spacer()
                                Text("Continue").fontWeight(.semibold).foregroundStyle(Theme.accent)
                            }
                            .padding(.horizontal, 14)
                            .frame(minHeight: 56)
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(Theme.Answer.positiveBorder))
                            .contentShape(RoundedRectangle(cornerRadius: 14))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("learn.resume")
                    }
                    VStack(alignment: .leading, spacing: 8) {
                        Text("How many phrases").font(.subheadline).foregroundStyle(Theme.textSecondary)
                        Picker("How many phrases", selection: $selection) {
                            ForEach(LearningRoundSelection.allCases) { option in
                                Text(option == .all ? AppLanguage.format("All %d", available.count) : option.title).tag(option)
                            }
                        }
                        .pickerStyle(.segmented)
                        .accessibilityIdentifier("learn.size")
                    }
                    Toggle(isOn: $includeResting) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Add resting phrases")
                            Text(restingCaption).font(.subheadline).foregroundStyle(Theme.textSecondary)
                        }
                    }
                    .tint(Theme.accent)
                    .accessibilityIdentifier("learn.ignore-cooldown")
                    Button { start(.new(selection, includeResting: includeResting)) } label: {
                        Text(roundCount > 0 ? AppLanguage.format("Start · %d", roundCount) : AppLanguage.text("Start round"))
                            .font(.headline)
                            .frame(maxWidth: .infinity, minHeight: 32)
                    }
                    .nativePrimaryAction()
                    .controlSize(.large)
                    .disabled(roundCount == 0)
                    .accessibilityIdentifier("learn.start")
                    if roundCount == 0 {
                        Text(AppLanguage.text(entries.contains(where: \.isLearningEligible)
                             ? "Every phrase is resting. Turn on Add resting phrases to repeat them now."
                             : "Phrases join practice once they have a translation."))
                            .font(.footnote).foregroundStyle(Theme.textSecondary)
                    }
                    NavigationLink { PracticeSettingsView() } label: {
                        Text("Repeat intervals").font(.subheadline).frame(minHeight: 44)
                    }
                    .tint(Theme.textSecondary)
                    .accessibilityIdentifier("practice.settings")
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 8)
            }
            .background(NativeDesign.page)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationBackground(NativeDesign.page)
    }

    private var summary: String {
        let new = available.prefix(roundCount).count(where: { $0.learningLevel == 1 })
        guard readyCount > 0 else { return AppLanguage.text("No phrases are due right now") }
        return AppLanguage.format("%d ready · %d new · %@", readyCount, new, RoundEstimate.text(count: roundCount))
    }

    private var restingCaption: String {
        let resting = LearningRoundPool.availableCount(from: entries, ignoreCooldown: true) - readyCount
        return resting > 0 ? AppLanguage.format("%d more whose repeat time has not come", resting)
            : AppLanguage.text("No resting phrases")
    }
}
