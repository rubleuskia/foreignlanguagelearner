import Foundation

/// A listening card: the phrase heard and its dictionary translation, which stays the correct answer.
struct ListeningInput: Codable, Equatable, Sendable {
    let phrase: String
    let dictionaryTranslation: String
    let sourceLanguage: String
    let targetLanguage: String
}

struct ListeningChoices: Codable, Equatable, Sendable {
    let correct: String
    let distractors: [String]

    func validated() throws -> Self {
        let values = ([correct] + distractors).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        let normalized = values.map { $0.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
            .components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ") }
        guard distractors.count == 4, values.allSatisfy({ !$0.isEmpty && $0.utf16.count <= 4000 }),
              Set(normalized).count == 5 else { throw ContextAnalysisError.invalidOutput }
        return Self(correct: correct, distractors: Array(values.dropFirst()))
    }
}
