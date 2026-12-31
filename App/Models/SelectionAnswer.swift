import Foundation
import SwiftData

/// The paid answer about a word or phrase in its sentence, kept on the device: the same selection asked for again shows it
/// without another request for a month (`AnswerCache`).
@Model final class SelectionAnswer {
    @Attribute(.unique) var key: String
    var translation: String
    var explanation: String
    var createdAt: Date
    /// The answer of the dearer model ("More precise"). It takes the place of the usual one.
    var isPrecise: Bool = false

    init(request: ContextAnalysisRequest, translation: String, explanation: String, precise: Bool = false) {
        key = Self.key(for: request)
        self.translation = translation
        self.explanation = explanation
        createdAt = .now
        isPrecise = precise
    }

    /// What the answer depends on: the words, the place they stand at in their sentence, and the languages.
    static func key(for request: ContextAnalysisRequest) -> String {
        let parts = [SourceLanguage.canonical(request.sourceLanguage), SourceLanguage.canonical(request.targetLanguage),
                     request.selectedText, request.contextFragment, String(request.selectionLocationUTF16)]
        return SentenceTranslation.digest(String(data: try! JSONEncoder().encode(parts), encoding: .utf8)!)
    }

    @MainActor static func find(_ key: String, in context: ModelContext) -> SelectionAnswer? {
        let oldest = AnswerCache.oldest()
        var descriptor = FetchDescriptor<SelectionAnswer>(predicate: #Predicate { $0.key == key && $0.createdAt >= oldest })
        descriptor.fetchLimit = 1
        return try? context.fetch(descriptor).first
    }

    /// Takes the place of the earlier answer. A failure to keep it only means that it is asked for again.
    @MainActor static func keep(_ translation: String, explanation: String, precise: Bool = false,
                                for request: ContextAnalysisRequest, in context: ModelContext) {
        let key = key(for: request)
        if let old = try? context.fetch(FetchDescriptor<SelectionAnswer>(predicate: #Predicate { $0.key == key })).first {
            old.translation = translation
            old.explanation = explanation
            old.isPrecise = precise
            old.createdAt = .now
        } else {
            context.insert(SelectionAnswer(request: request, translation: translation, explanation: explanation, precise: precise))
        }
        do { try context.save() } catch { context.rollback() }
    }
}
