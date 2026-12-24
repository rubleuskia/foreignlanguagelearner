import SwiftUI

/// "Send feedback" in Settings: the message form and the account's earlier messages with their answers.
struct FeedbackView: View {
    /// `AppLanguage.text` reads UserDefaults, which SwiftUI does not track: observing the key re-renders on a language change.
    @AppStorage(AppLanguage.key) private var interfaceLanguage = AppLanguage.deviceDefault
    @State private var account = AccountModel.shared
    @State private var model = FeedbackModel()

    var body: some View {
        Form { Group {
            if model.signedIn {
                form
                if let items = model.list?.items, !items.isEmpty {
                    Section { ForEach(items) { row($0) } } header: { Text(AppLanguage.text("Your messages")) }
                }
            } else {
                Section {
                    Text(AppLanguage.text("Sign in to send feedback: the answer comes to your account."))
                        .accessibilityIdentifier("feedback.sign-in")
                }
                AccountSection()
            }
        }.themeRows() }
        .nativeForm()
        .navigationTitle(AppLanguage.text("Send feedback"))
        .overlay { if model.loading, model.list == nil { ProgressView() } }
        .refreshable { await model.load() }
        .task(id: account.profile.id) { await model.load() }
    }

    private var form: some View {
        Section {
            if model.limitReached {
                Text(FeedbackError.limitReached.localizedDescription).accessibilityIdentifier("feedback.limit")
            } else {
                TextField(AppLanguage.text("What does not work or what is missing?"), text: $model.text, axis: .vertical)
                    .lineLimit(4...12)
                    .disabled(model.sending)
                    .accessibilityIdentifier("feedback.text")
                if model.length > FeedbackDraft.maximumLength {
                    Text(AppLanguage.format("The message is too long: %d of %d characters.", model.length, FeedbackDraft.maximumLength))
                        .font(.caption).foregroundStyle(.red)
                }
                Button { Task { await model.send() } } label: {
                    if model.sending { ProgressView() } else { Text(AppLanguage.text("Send")) }
                }
                .disabled(!model.canSend)
                .accessibilityIdentifier("feedback.send")
            }
            if let message = model.message, !(model.limitReached && message == FeedbackError.limitReached.localizedDescription) {
                Text(message).font(.caption).foregroundStyle(.red).accessibilityIdentifier("feedback.error")
            }
        } footer: {
            if !model.limitReached {
                Text(AppLanguage.text("The app version, device model, system version and language are sent with the message. The answer will appear here."))
            }
        }
    }

    private func row(_ item: FeedbackMessage) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(AppLanguage.text(item.status == .pending ? "Waiting for an answer" : "Answered"))
                    .foregroundStyle(item.status == .pending ? Theme.textSecondary : Color.accentColor)
                Spacer()
                Text(date(item.createdAt)).foregroundStyle(Theme.textSecondary)
            }
            .font(.caption)
            Text(item.text)
            if let answer = item.answer {
                VStack(alignment: .leading, spacing: 4) {
                    Text(AppLanguage.text("Answer")).font(.caption).foregroundStyle(Theme.textSecondary)
                    Text(answer).accessibilityIdentifier("feedback.answer")
                }
                .padding(.leading, 12)
                .overlay(alignment: .leading) { Capsule().fill(Color.accentColor).frame(width: 3) }
            }
        }
        .textSelection(.enabled)
        .padding(.vertical, 4)
    }

    private func date(_ seconds: Int) -> String {
        Date(timeIntervalSince1970: TimeInterval(seconds))
            .formatted(.dateTime.day().month(.abbreviated).year().locale(Locale(identifier: AppLanguage.current)))
    }
}
