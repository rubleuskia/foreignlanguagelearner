import Foundation
import SwiftData

/// The paid answer to a question about a sentence, kept on the device: the same question about the same sentence shows it again
/// without another request.
@Model final class SentenceAnswer {
    @Attribute(.unique) var key: String
    var answer: String
    var createdAt: Date

    init(input: SentenceQuestionInput, answer: String) {
        key = Self.key(for: input)
        self.answer = answer
        createdAt = .now
    }

    static func key(for input: SentenceQuestionInput) -> String {
        let encoder = JSONEncoder(); encoder.outputFormatting = .sortedKeys
        return SentenceTranslation.digest(String(data: try! encoder.encode(input), encoding: .utf8)!)
    }

    @MainActor static func find(_ input: SentenceQuestionInput, in context: ModelContext) -> String? {
        let key = key(for: input)
        var descriptor = FetchDescriptor<SentenceAnswer>(predicate: #Predicate { $0.key == key })
        descriptor.fetchLimit = 1
        return try? context.fetch(descriptor).first?.answer
    }

    /// A failure to keep the answer only means that the question costs a request again.
    @MainActor static func keep(_ answer: String, for input: SentenceQuestionInput, in context: ModelContext) {
        guard find(input, in: context) == nil else { return }
        let value = SentenceAnswer(input: input, answer: answer)
        context.insert(value)
        do { try context.save() } catch { context.delete(value) }
    }
}
