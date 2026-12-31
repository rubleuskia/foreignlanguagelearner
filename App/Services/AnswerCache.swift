import Foundation
import os
import SwiftData

/// Every answer of the model is kept on the device for a month, so the same question does not use requests again. What is saved
/// in the dictionary belongs to the learner and has no term.
enum AnswerCache {
    static let days = 30

    /// Answers made before this moment are asked for again.
    static func oldest(now: Date = .now) -> Date { now.addingTimeInterval(-Double(days) * 86_400) }

    private static let resets = OSAllocatedUnfairLock(initialState: 0)
    /// Grows with every reset: answers held in memory from an earlier generation are not shown.
    static var generation: Int { resets.withLock { $0 } }

    /// Deletes the answers whose month is over, on opening a profile. The page of a book loses its translation with them and gets a
    /// new one the next time it is translated.
    @MainActor static func removeExpired(in context: ModelContext, now: Date = .now) throws {
        let limit = oldest(now: now)
        try context.delete(model: SelectionAnswer.self, where: #Predicate { $0.createdAt < limit })
        try context.delete(model: SentenceAnswer.self, where: #Predicate { $0.createdAt < limit })
        try context.delete(model: ListeningAnswer.self, where: #Predicate { $0.createdAt < limit })
        let old = try context.fetch(FetchDescriptor<SentenceTranslation>(predicate: #Predicate { $0.createdAt < limit }))
        if !old.isEmpty {
            let keys = Set(old.map(\.key))
            for place in try context.fetch(FetchDescriptor<BookSentenceTranslation>()) where keys.contains(place.translationKey) { context.delete(place) }
            old.forEach(context.delete)
        }
        try context.save()
    }

    /// Forgets every answer. The phrases of the dictionary keep the translation they show until a new one replaces it: each asks
    /// for it when it is opened next (`ContextualTranslationCoordinator.refreshIfNeeded`).
    @MainActor static func reset(in context: ModelContext, words: URL? = WordExplanationCache.defaultFile) throws {
        do {
            try context.delete(model: SelectionAnswer.self)
            try context.delete(model: SentenceAnswer.self)
            try context.delete(model: ListeningAnswer.self)
            try context.delete(model: BookSentenceTranslation.self)
            try context.delete(model: SentenceTranslation.self)
            for entry in try context.fetch(FetchDescriptor<DictionaryEntry>()) where entry.hasModelTranslation { entry.needsFreshTranslation = true }
            try context.save()
        } catch { context.rollback(); throw error }
        if let words, FileManager.default.fileExists(atPath: words.path) { try FileManager.default.removeItem(at: words) }
        resets.withLock { $0 += 1 }
    }
}
