import SwiftUI

/// Lets the user describe a synchronization problem captured at a moment of the book player and send it for review.
struct SyncReportSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State var report: SyncReport
    var service = SyncReportService()
    var onSent: () -> Void = {}
    @State private var kind: SyncReportKind = .late
    @State private var comment = ""
    @State private var sending = false
    @State private var error: String?

    private var activeText: String? {
        (report.segments.first(where: \.active) ?? report.segments.last { ($0.start ?? .infinity) <= report.playback.position })?.text
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    LabeledContent("Track", value: report.track.title)
                    LabeledContent("Position", value: Self.time(report.playback.position))
                    if let activeText { Text(activeText).font(.callout).foregroundStyle(.secondary).lineLimit(4) }
                } header: { Text("Captured moment") } footer: {
                    Text("The report includes the book and track, this position, the nearby lines and word timings, the playback speed, and the app and device versions.")
                }
                Section("What is wrong?") {
                    Picker("Problem", selection: $kind) {
                        ForEach(SyncReportKind.allCases) { Text(AppLanguage.text($0.title)).tag($0) }
                    }
                    .pickerStyle(.inline).labelsHidden()
                    .accessibilityIdentifier("sync-report.kind")
                }
                Section("Comment (optional)") {
                    TextField("For example: the highlight is one sentence behind", text: $comment, axis: .vertical)
                        .lineLimit(2...6)
                        .accessibilityIdentifier("sync-report.comment")
                }
                if let error { Section { Text(error).foregroundStyle(.red) } }
            }
            .navigationTitle("Report a sync issue")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(sending) }
                ToolbarItem(placement: .confirmationAction) {
                    if sending { ProgressView() } else {
                        Button("Send") { Task { await send() } }.accessibilityIdentifier("sync-report.send")
                    }
                }
            }
            .interactiveDismissDisabled(sending)
        }
    }

    private func send() async {
        sending = true; error = nil
        defer { sending = false }
        var value = report
        value.kind = kind.rawValue
        let trimmed = comment.trimmingCharacters(in: .whitespacesAndNewlines)
        value.comment = trimmed.isEmpty ? nil : String(trimmed.prefix(1000))
        do {
            try await service.send(value)
            onSent()
            dismiss()
        } catch {
            self.error = AppLanguage.text(error.localizedDescription)
        }
    }

    static func time(_ seconds: Double) -> String {
        let total = Int(seconds.rounded(.down))
        return total >= 3600 ? String(format: "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60) : String(format: "%d:%02d", total / 60, total % 60)
    }
}
