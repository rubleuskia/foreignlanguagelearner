import SwiftUI

/// Capture rows when opening. Playback ticks and saved positions must not rebuild an open picker.
struct ChapterPickerSnapshot: Identifiable {
    struct Chapter: Identifiable {
        let id: String
        let title: String
        let completed: Bool
        let duration: TimeInterval
    }
    let id = UUID()
    let chapters: [Chapter]
    let selectedID: String?
}

struct ChapterPickerView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var typeSize
    let snapshot: ChapterPickerSnapshot
    let select: (String) -> Void

    var body: some View {
        NavigationStack {
            List(snapshot.chapters) { chapter in
                Button {
                    select(chapter.id)
                    dismiss()
                } label: {
                    // Side by side, the duration and the marks leave the title a few letters per line at accessibility sizes.
                    let layout = typeSize.isAccessibilitySize
                        ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout())
                    layout {
                        VStack(alignment: .leading, spacing: 4) {
                            WholeWords(chapter.title).font(.headline).foregroundStyle(.primary)
                            WholeWords(AppLanguage.text(chapter.id == snapshot.selectedID ? "Current chapter" : chapter.completed ? "Read" : "Not read yet"))
                                .font(.caption).foregroundStyle(Theme.textSecondary)
                        }
                        if !typeSize.isAccessibilitySize { Spacer() }
                        HStack {
                            Text(Self.formattedDuration(chapter.duration))
                                .font(.subheadline.monospacedDigit())
                                .foregroundStyle(Theme.textSecondary)
                                .lineLimit(1).fixedSize()
                            if chapter.completed { Image(systemName: "checkmark.circle") }
                            if chapter.id == snapshot.selectedID { Image(systemName: "speaker.wave.2.fill") }
                        }
                        // A checkmark symbol makes the whole row "selected" for VoiceOver; the row's label says everything.
                        .accessibilityHidden(true)
                    }
                    .frame(minHeight: 44)
                }
                .accessibilityLabel(Self.accessibilityLabel(chapter, selectedID: snapshot.selectedID))
                .accessibilityAddTraits(chapter.id == snapshot.selectedID ? .isSelected : [])
                .accessibilityIdentifier("reader.chapter.\(chapter.id)")
            }
            .accessibilityIdentifier("reader.chapters-list")
            .nativeForm()
            .navigationTitle("Chapters")
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
    }

    /// Title, status, duration and (for the current chapter) whether it was read: each said once.
    static func accessibilityLabel(_ chapter: ChapterPickerSnapshot.Chapter, selectedID: String?) -> String {
        let current = chapter.id == selectedID
        var parts = [chapter.title,
                     AppLanguage.text(current ? "Current chapter" : chapter.completed ? "Read" : "Not read yet"),
                     AppLanguage.format("Audio duration %@", formattedDuration(chapter.duration))]
        if current, chapter.completed { parts.append(AppLanguage.text("Read")) }
        return parts.joined(separator: ", ")
    }

    private static func formattedDuration(_ duration: TimeInterval) -> String {
        guard duration.isFinite, duration >= 0, duration < Double(Int.max) else { return "–" }
        let seconds = Int(duration.rounded())
        let hours = seconds / 3_600
        let minutes = (seconds % 3_600) / 60
        let remainder = seconds % 60
        return hours > 0
            ? String(format: "%d:%02d:%02d", hours, minutes, remainder)
            : String(format: "%d:%02d", minutes, remainder)
    }
}
