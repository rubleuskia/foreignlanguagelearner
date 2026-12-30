import Foundation
import SwiftData

/// The paid answer about a word or phrase in its sentence, kept on the device: the same selection asked for again shows it
/// without another request.
@Model final class SelectionAnswer {
    @Attribute(.unique) var key: String
    var translation: String
    var explanation: String
    var createdAt: Date

    init(request: ContextAnalysisRequest, translation: String, explanation: String) {
        key = Self.key(for: request)
        self.translation = translation
        self.explanation = explanation
        createdAt = .now
    }

    /// What the answer depends on: the words, the place they stand at in their sentence, and the languages.
    static func key(for request: ContextAnalysisRequest) -> String {
        let parts = [SourceLanguage.canonical(request.sourceLanguage), SourceLanguage.canonical(request.targetLanguage),
                     request.selectedText, request.contextFragment, String(request.selectionLocationUTF16)]
        return SentenceTranslation.digest(String(data: try! JSONEncoder().encode(parts), encoding: .utf8)!)
    }

    @MainActor static func find(_ key: String, in context: ModelContext) -> SelectionAnswer? {
        var descriptor = FetchDescriptor<SelectionAnswer>(predicate: #Predicate { $0.key == key })
        descriptor.fetchLimit = 1
        return try? context.fetch(descriptor).first
    }
}
