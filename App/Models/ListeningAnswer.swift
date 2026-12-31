import Foundation
import SwiftData

/// The paid wrong choices of a listening card, kept on the device: the same phrase with the same translation is practised again
/// without another request.
@Model final class ListeningAnswer {
    @Attribute(.unique) var key: String
    var distractors: [String]
    var createdAt: Date

    init(input: ListeningInput, distractors: [String]) {
        key = Self.key(for: input)
        self.distractors = distractors
        createdAt = .now
    }

    static func key(for input: ListeningInput) -> String {
        let encoder = JSONEncoder(); encoder.outputFormatting = .sortedKeys
        return SentenceTranslation.digest(String(data: try! encoder.encode(input), encoding: .utf8)!)
    }

    @MainActor static func find(_ input: ListeningInput, in context: ModelContext) -> ListeningChoices? {
        let key = key(for: input), oldest = AnswerCache.oldest()
        var descriptor = FetchDescriptor<ListeningAnswer>(predicate: #Predicate { $0.key == key && $0.createdAt >= oldest })
        descriptor.fetchLimit = 1
        guard let answer = try? context.fetch(descriptor).first else { return nil }
        return try? ListeningChoices(correct: input.dictionaryTranslation, distractors: answer.distractors).validated()
    }

    /// A failure to keep the choices only means that they are asked for again.
    @MainActor static func keep(_ choices: ListeningChoices, for input: ListeningInput, in context: ModelContext) {
        let key = key(for: input)
        if let old = try? context.fetch(FetchDescriptor<ListeningAnswer>(predicate: #Predicate { $0.key == key })).first {
            old.distractors = choices.distractors
            old.createdAt = .now
        } else {
            context.insert(ListeningAnswer(input: input, distractors: choices.distractors))
        }
        do { try context.save() } catch { context.rollback() }
    }
}
