import Foundation
import Observation

/// The account backend as the feedback screen needs it.
struct FeedbackBackend: Sendable {
    var signedIn: @MainActor @Sendable () -> Bool
    var list: @Sendable () async throws -> FeedbackList
    var send: @Sendable (FeedbackDraft) async throws -> FeedbackMessage

    static let live: FeedbackBackend = {
        #if DEBUG
        if FeedbackUIFixture.enabled { return FeedbackUIFixture().backend }
        #endif
        let service = FeedbackService()
        return FeedbackBackend(signedIn: { !AccountModel.shared.profile.isGuest },
                               list: { try await service.list() }, send: { try await service.send($0) })
    }()
}

@MainActor @Observable
final class FeedbackModel {
    var text = ""
    private(set) var list: FeedbackList?
    private(set) var loading = false
    private(set) var sending = false
    private(set) var message: String?

    private let backend: FeedbackBackend
    private let client: SyncReport.Client
    /// The last draft that may have reached the server: the same text goes out again under the same identifier.
    private var draft: FeedbackDraft?
    /// Messages the server took from this screen, to recognise a list that was made before the last of them.
    private var sentCount = 0

    init(backend: FeedbackBackend = .live, client: SyncReport.Client = SyncReport.currentClient()) {
        self.backend = backend; self.client = client
    }

    var signedIn: Bool { backend.signedIn() }
    var limitReached: Bool { list?.limitReached == true }
    var length: Int { FeedbackDraft.clean(text).utf16.count }
    var canSend: Bool { !sending && !limitReached && length > 0 && length <= FeedbackDraft.maximumLength }

    func load() async {
        guard signedIn else { list = nil; return }
        loading = true; message = nil; defer { loading = false }
        do {
            var answer: FeedbackList, known: Int
            repeat {
                known = sentCount
                answer = try await backend.list()
            } while known != sentCount
            list = answer
        }
        catch where error.isCancellation { }
        catch { message = AppLanguage.text(error.localizedDescription) }
    }

    func send() async {
        guard canSend else { return }
        let clean = FeedbackDraft.clean(text)
        let draft = self.draft.flatMap { $0.text == clean ? $0 : nil }
            ?? FeedbackDraft(feedbackId: UUID().uuidString.lowercased(), text: clean, client: client)
        self.draft = draft
        sending = true; message = nil; defer { sending = false }
        do {
            let sent = try await backend.send(draft)
            self.draft = nil; text = ""; sentCount += 1
            if list != nil { list?.items.removeAll { $0.id == sent.id }; list?.items.insert(sent, at: 0) }
            else { await load() }
        } catch FeedbackError.limitReached {
            // Messages sent from another device: the list shows what is waiting.
            await load()
            message = FeedbackError.limitReached.localizedDescription
        } catch where error.isCancellation { }
        catch { message = AppLanguage.text(error.localizedDescription) }
    }
}

#if DEBUG
/// `--feedback-fixture`: a signed-in account with two waiting messages and an answered one, without a backend.
actor FeedbackUIFixture {
    static let enabled = ProcessInfo.processInfo.arguments.contains("--feedback-fixture")
    private var list = FeedbackList(pendingLimit: 3, items: [
        .init(id: "2", text: "Add a sleep timer", status: .pending, createdAt: 1_798_000_000, answer: nil, answeredAt: nil),
        .init(id: "1", text: "The player skips a chapter", status: .pending, createdAt: 1_797_900_000, answer: nil, answeredAt: nil),
        .init(id: "0", text: "Can I read my own books?", status: .answered, createdAt: 1_797_000_000,
              answer: "Yes: Library, then Add book.", answeredAt: 1_797_050_000),
    ])

    nonisolated var backend: FeedbackBackend {
        FeedbackBackend(signedIn: { true }, list: { await self.list }, send: { try await self.add($0) })
    }

    private func add(_ draft: FeedbackDraft) throws -> FeedbackMessage {
        guard !list.limitReached else { throw FeedbackError.limitReached }
        let message = FeedbackMessage(id: draft.feedbackId, text: draft.text, status: .pending,
                                      createdAt: Int(Date.now.timeIntervalSince1970), answer: nil, answeredAt: nil)
        list.items.insert(message, at: 0)
        return message
    }
}
#endif
