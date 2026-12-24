import Foundation

enum LearningRoundSelection: String, CaseIterable, Identifiable, Codable, Sendable {
    case five
    case ten
    case twenty
    case all

    var id: Self { self }

    var title: String {
        switch self {
        case .five: "5"
        case .ten: "10"
        case .twenty: "20"
        case .all: "All"
        }
    }

    func count(available: Int) -> Int {
        switch self {
        case .five: min(5, available)
        case .ten: min(10, available)
        case .twenty: min(20, available)
        case .all: available
        }
    }
}

struct LearningRoundState: Codable, Equatable, Sendable {
    var sourceLanguage: String? = nil
    var initialLevels: [UUID: Int]? = nil
    private(set) var wrongAttemptsByEntry: [UUID: Int]? = nil
    let selection: LearningRoundSelection
    private(set) var selectedIDs: [UUID]
    private(set) var pendingIDs: [UUID]
    private(set) var completedIDs: [UUID]
    private(set) var skippedIDs: [UUID]
    private(set) var wrongAttemptCount: Int
    private(set) var currentPresentationID: UUID

    init(selection: LearningRoundSelection, selectedIDs: [UUID],
         presentationID: UUID = UUID(), sourceLanguage: String? = nil) {
        var seen = Set<UUID>()
        let unique = selectedIDs.filter { seen.insert($0).inserted }
        self.sourceLanguage = sourceLanguage.map(SourceLanguage.canonical)
        self.selection = selection
        self.selectedIDs = unique
        self.pendingIDs = unique
        self.completedIDs = []
        self.skippedIDs = []
        self.wrongAttemptCount = 0
        self.currentPresentationID = presentationID
    }

    var hasAnswers: Bool { rightAttemptCount > 0 || wrongAttemptCount > 0 }
    var canResume: Bool { hasAnswers && !isComplete && hasValidPartition }

    var totalSelectedCount: Int { selectedIDs.count }
    var rightAttemptCount: Int { completedIDs.count }
    var isComplete: Bool { !selectedIDs.isEmpty && pendingIDs.isEmpty }
    var currentID: UUID? { pendingIDs.first }

    @discardableResult
    mutating func recordAnswer(entryID: UUID, presentationID: UUID, right: Bool,
                               nextPresentationID: UUID = UUID()) -> Bool {
        guard currentID == entryID, currentPresentationID == presentationID else { return false }
        pendingIDs.removeFirst()
        if right {
            completedIDs.append(entryID)
        } else {
            wrongAttemptCount += 1
            var attempts = wrongAttemptsByEntry ?? [:]
            attempts[entryID, default: 0] += 1
            wrongAttemptsByEntry = attempts
            pendingIDs.append(entryID)
        }
        currentPresentationID = nextPresentationID
        return true
    }

    @discardableResult
    mutating func skip(entryID: UUID, presentationID: UUID,
                       nextPresentationID: UUID = UUID()) -> Bool {
        guard currentID == entryID, currentPresentationID == presentationID else { return false }
        pendingIDs.removeFirst()
        skippedIDs.append(entryID)
        currentPresentationID = nextPresentationID
        return true
    }

    mutating func renewPresentation() {
        currentPresentationID = UUID()
    }

    /// The round as if the phrases outside `ids` had never been in it.
    func keeping(_ ids: Set<UUID>) -> LearningRoundState {
        var result = self
        result.selectedIDs.removeAll { !ids.contains($0) }
        result.pendingIDs.removeAll { !ids.contains($0) }
        result.completedIDs.removeAll { !ids.contains($0) }
        result.skippedIDs.removeAll { !ids.contains($0) }
        result.initialLevels = initialLevels?.filter { ids.contains($0.key) }
        result.wrongAttemptsByEntry = wrongAttemptsByEntry?.filter { ids.contains($0.key) }
        result.wrongAttemptCount -= (wrongAttemptsByEntry ?? [:]).filter { !ids.contains($0.key) }.values.reduce(0, +)
        return result
    }

    var hasValidPartition: Bool {
        let selected = Set(selectedIDs)
        let pending = Set(pendingIDs)
        let completed = Set(completedIDs)
        let skipped = Set(skippedIDs)
        return selected.count == selectedIDs.count
            && pending.count == pendingIDs.count
            && completed.count == completedIDs.count
            && skipped.count == skippedIDs.count
            && pending.isDisjoint(with: completed)
            && pending.isDisjoint(with: skipped)
            && completed.isDisjoint(with: skipped)
            && pending.union(completed).union(skipped) == selected
    }
}

enum LearningAnswerTransaction {
    @discardableResult
    @MainActor
    static func apply(entry: DictionaryEntry, round: inout LearningRoundState,
                      expectedEntryID: UUID, presentationID: UUID, right: Bool,
                      save: () throws -> Void) throws -> Bool {
        guard round.currentID == expectedEntryID,
              round.currentPresentationID == presentationID,
              entry.id == expectedEntryID,
              entry.isReviewEligible,
              round.sourceLanguage == nil || SourceLanguage.canonical(entry.sourceLanguageCode) == round.sourceLanguage else { return false }
        let previousLevel = entry.learningLevel
        let previousDate = entry.levelChangedAt
        let promotionBlocked = right && (round.wrongAttemptsByEntry?[entry.id] ?? 0) >= 4
        entry.learningLevel = promotionBlocked ? previousLevel : LearningLevel.adjusted(previousLevel, correct: right)
        // A learnt phrase that is remembered stays learnt; its date restarts the 30-day check.
        if entry.learningLevel != previousLevel || previousLevel == 4 { entry.levelChangedAt = .now }
        let activity = ActivityHistory.levelChange(entry: entry, from: previousLevel, origin: "practice")
        do {
            try save()
            _ = round.recordAnswer(entryID: expectedEntryID,
                                   presentationID: presentationID, right: right)
            return true
        } catch {
            if let activity { entry.modelContext?.delete(activity) }
            entry.learningLevel = previousLevel
            entry.levelChangedAt = previousDate
            throw error
        }
    }
}

enum LearningCompletion {
    @MainActor
    static func learntEntries(from entries: [DictionaryEntry]) -> [DictionaryEntry] {
        entries.filter {
            $0.learningLevel == 4
                && $0.targetLanguageCode == "ru"
                && $0.translationStatus == .ready
                && $0.hasTranslation
        }.sorted {
            if $0.createdAt != $1.createdAt { return $0.createdAt > $1.createdAt }
            return $0.id.uuidString < $1.id.uuidString
        }
    }
}

enum LearningPreviewAction: Equatable, Sendable {
    case startLearning, moveToNextLevel, markAsKnown, skip
}

struct LearningPreviewState: Equatable, Sendable {
    var sourceLanguage: String? = nil
    let selection: LearningRoundSelection
    let selectedIDs: [UUID]
    private(set) var pendingIDs: [UUID]
    private(set) var learningIDs: [UUID] = []
    private(set) var currentPresentationID: UUID

    init(selection: LearningRoundSelection, selectedIDs: [UUID], presentationID: UUID = UUID(), sourceLanguage: String? = nil) {
        var seen = Set<UUID>()
        let unique = selectedIDs.filter { seen.insert($0).inserted }
        self.sourceLanguage = sourceLanguage.map(SourceLanguage.canonical)
        self.selection = selection
        self.selectedIDs = unique
        self.pendingIDs = unique
        self.currentPresentationID = presentationID
    }

    var currentID: UUID? { pendingIDs.first }
    var isComplete: Bool { pendingIDs.isEmpty }
    var reviewedCount: Int { selectedIDs.count - pendingIDs.count }

    @discardableResult
    mutating func advance(entryID: UUID, presentationID: UUID, learn: Bool) -> Bool {
        guard currentID == entryID, currentPresentationID == presentationID else { return false }
        pendingIDs.removeFirst()
        if learn { learningIDs.append(entryID) }
        currentPresentationID = UUID()
        return true
    }
}

enum LearningPreviewTransaction {
    @discardableResult
    @MainActor static func apply(entry: DictionaryEntry, preview: inout LearningPreviewState,
                                 presentationID: UUID, action: LearningPreviewAction,
                                 save: () throws -> Void) throws -> Bool {
        guard preview.currentID == entry.id, preview.currentPresentationID == presentationID,
              entry.isReviewEligible,
              preview.sourceLanguage == nil || SourceLanguage.canonical(entry.sourceLanguageCode) == preview.sourceLanguage else { return false }
        let oldLevel = entry.learningLevel
        let oldDate = entry.levelChangedAt
        switch action {
        case .startLearning, .skip: break
        case .moveToNextLevel: entry.learningLevel = LearningLevel.adjusted(oldLevel, correct: true)
        case .markAsKnown: entry.learningLevel = 4
        }
        if entry.learningLevel != oldLevel { entry.levelChangedAt = .now }
        let activity = ActivityHistory.levelChange(entry: entry, from: oldLevel, origin: "preview")
        do {
            if entry.learningLevel != oldLevel {
                try save()
            }
            return preview.advance(entryID: entry.id, presentationID: presentationID,
                                   learn: action == .startLearning)
        } catch {
            if let activity { entry.modelContext?.delete(activity) }
            entry.learningLevel = oldLevel
            entry.levelChangedAt = oldDate
            throw error
        }
    }
}

/// Builds a round: phrases missed in listening first, then due reviews (lowest level first),
/// new phrases capped at a third of the round while reviews remain, and at most two learnt
/// phrases whose 30-day check is due. Leftover space is filled with whatever is still eligible.
enum LearningRoundPool {
    static let learntPerRound = 2

    @MainActor
    static func entries(from entries: [DictionaryEntry], limit: Int = .max,
                        ignoreCooldown: Bool = false, now: Date = .now,
                        defaults: UserDefaults = .standard) -> [DictionaryEntry] {
        let limit = max(0, limit)
        var seen = Set<UUID>()
        let eligible = entries.filter { $0.isReviewEligible && seen.insert($0.id).inserted }
        let missed = ListeningMisses.ids(defaults: defaults)
        func ready(_ entry: DictionaryEntry) -> Bool {
            ignoreCooldown || LearningCooldown.isReady(entry, now: now, defaults: defaults)
        }
        let misses = eligible.filter { missed.contains($0.id) && $0.learningLevel < 4 }.shuffled()
        let rest = eligible.filter { !missed.contains($0.id) }
        let reviews = (2...3).flatMap { level in rest.filter { $0.learningLevel == level && ready($0) }.shuffled() }
        let new = rest.filter { $0.learningLevel == 1 && ready($0) }.shuffled()
        // Learnt phrases always wait for their own interval, even when cooldown is ignored.
        let learnt = rest.filter { $0.learningLevel == 4 && LearningCooldown.isReady($0, now: now, defaults: defaults) }
            .shuffled().prefix(learntPerRound)
        // About a third of the round goes to new phrases so reviews never crowd them out.
        let newQuota = min(new.count, reviews.isEmpty && misses.isEmpty ? new.count : max(1, limit / 3))
        let reviewRoom = max(0, limit - misses.count - newQuota)
        let ordered = misses + reviews.prefix(reviewRoom) + new.prefix(newQuota) + learnt
            + reviews.dropFirst(reviewRoom) + new.dropFirst(newQuota)
        return Array(ordered.prefix(limit))
    }

    /// The number a round can hold now: everything ready below learnt plus the learnt quota.
    @MainActor
    static func availableCount(from entries: [DictionaryEntry], ignoreCooldown: Bool = false,
                               now: Date = .now, defaults: UserDefaults = .standard) -> Int {
        self.entries(from: entries, ignoreCooldown: ignoreCooldown, now: now, defaults: defaults).count
    }
}

/// Phrases answered wrongly in listening practice; they open the next practice round.
enum ListeningMisses {
    static let key = "learning.listening-misses.v1"

    static func ids(defaults: UserDefaults = .standard) -> Set<UUID> {
        Set((defaults.stringArray(forKey: key) ?? []).compactMap(UUID.init(uuidString:)))
    }

    static func add(_ id: UUID, defaults: UserDefaults = .standard) {
        var values = ids(defaults: defaults)
        values.insert(id)
        defaults.set(values.map(\.uuidString).sorted(), forKey: key)
    }

    static func remove(_ id: UUID, defaults: UserDefaults = .standard) {
        var values = ids(defaults: defaults)
        guard values.remove(id) != nil else { return }
        defaults.set(values.map(\.uuidString).sorted(), forKey: key)
    }
}

struct LearningAnswerUndo {
    let id = UUID()
    let entryID: UUID
    let previousLevel: Int
    let savedLevel: Int
    let previousRound: LearningRoundState
    let answeredRound: LearningRoundState
    let expiresAt: Date
    var previousLevelChangedAt: Date? = nil
    var savedLevelChangedAt: Date? = nil
    var right = true

    @MainActor
    func restore(entry: DictionaryEntry, round: inout LearningRoundState,
                 now: Date = .now, save: () throws -> Void) throws -> Bool {
        guard now < expiresAt, entry.id == entryID,
              entry.learningLevel == savedLevel,
              savedLevelChangedAt == nil || entry.levelChangedAt == savedLevelChangedAt,
              round.sourceLanguage == nil || SourceLanguage.canonical(entry.sourceLanguageCode) == round.sourceLanguage,
              round == answeredRound else { return false }
        let savedDate = entry.levelChangedAt
        let activity = previousLevel != savedLevel ? try ActivityHistory.event(entry: entry, date: savedLevelChangedAt) : nil
        activity?.reverted = true
        entry.learningLevel = previousLevel
        entry.levelChangedAt = previousLevelChangedAt
        do {
            try save()
            round = previousRound
            round.renewPresentation()
            return true
        } catch {
            activity?.reverted = false
            entry.learningLevel = savedLevel
            entry.levelChangedAt = savedDate
            throw error
        }
    }
}

/// Local checkpoint; word levels are saved separately on every accepted answer.
enum LearningRoundCheckpoint {
    static let key = "learning.unfinished-round.v1"
    static let recoveryKey = "learning.unfinished-round.recovery"

    static func all(defaults: UserDefaults = .standard) -> [String: LearningRoundState] {
        guard let data = defaults.data(forKey: key) else { return [:] }
        return (try? JSONDecoder().decode([String: LearningRoundState].self, from: data)) ?? [:]
    }

    static func load(defaults: UserDefaults = .standard) -> LearningRoundState? {
        guard let data = defaults.data(forKey: key) else { return nil }
        if let legacy = try? JSONDecoder().decode(LearningRoundState.self, from: data), legacy.canResume { return legacy }
        return all(defaults: defaults)[defaults.string(forKey: SourceLanguage.activeKey) ?? "pl"]
    }

    @MainActor static func validated(_ round: LearningRoundState, entries: [DictionaryEntry]) -> LearningRoundState? {
        validated(round, languagesByID: Dictionary(uniqueKeysWithValues: entries.map { ($0.id, $0.sourceLanguageCode) }))
    }

    /// A round goes on without the phrases deleted from the dictionary, while there is something left to ask.
    static func validated(_ round: LearningRoundState, languagesByID: [UUID: String]) -> LearningRoundState? {
        guard round.canResume else { return nil }
        var result = round.keeping(Set(languagesByID.keys))
        let languages = Set(result.selectedIDs.compactMap { languagesByID[$0] }.map(SourceLanguage.canonical))
        guard !result.pendingIDs.isEmpty, languages.count == 1, let language = languages.first,
              round.sourceLanguage == nil || round.sourceLanguage == language else { return nil }
        result.sourceLanguage = language
        return result
    }

    /// Pure view query; migration/repair is deferred until session setup.
    @MainActor static func peek(language: String, entries: [DictionaryEntry], defaults: UserDefaults = .standard) -> LearningRoundState? {
        let code = SourceLanguage.canonical(language)
        let candidate: LearningRoundState?
        if let data = defaults.data(forKey: key), let legacy = try? JSONDecoder().decode(LearningRoundState.self, from: data) {
            candidate = legacy
        } else { candidate = all(defaults: defaults)[code] }
        guard let candidate, let valid = validated(candidate, entries: entries), valid.sourceLanguage == code else { return nil }
        return valid
    }

    @MainActor static func load(language: String, entries: [DictionaryEntry], defaults: UserDefaults = .standard) -> LearningRoundState? {
        var rounds = all(defaults: defaults)
        if let data = defaults.data(forKey: key),
           let legacy = try? JSONDecoder().decode(LearningRoundState.self, from: data) {
            if let valid = validated(legacy, entries: entries), let code = valid.sourceLanguage { rounds[code] = valid }
            else { defaults.set("An older unfinished round could not be resumed because its phrases are missing or use different source languages. Your saved learning levels are unchanged.", forKey: recoveryKey) }
            replace(rounds, defaults: defaults)
        }
        if let data = defaults.data(forKey: key), !data.isEmpty,
           (try? JSONDecoder().decode([String: LearningRoundState].self, from: data)) == nil,
           (try? JSONDecoder().decode(LearningRoundState.self, from: data)) == nil {
            defaults.set("The unfinished round was unreadable. Your saved learning levels are unchanged.", forKey: recoveryKey)
            replace(rounds, defaults: defaults)
        }
        let code = SourceLanguage.canonical(language)
        guard let round = rounds[code] else { return nil }
        guard let valid = validated(round, entries: entries), valid.sourceLanguage == code else {
            defaults.set("The unfinished round could not be resumed because its phrases changed. Your saved learning levels are unchanged.", forKey: recoveryKey)
            rounds.removeValue(forKey: code)
            replace(rounds, defaults: defaults)
            return nil
        }
        return valid
    }

    static func replace(_ rounds: [String: LearningRoundState], defaults: UserDefaults = .standard) {
        if let data = try? JSONEncoder().encode(rounds) { defaults.set(data, forKey: key) }
    }

    static func save(_ round: LearningRoundState?, language: String? = nil, defaults: UserDefaults = .standard) {
        var rounds = all(defaults: defaults)
        let code = SourceLanguage.canonical(language ?? round?.sourceLanguage ?? defaults.string(forKey: SourceLanguage.activeKey) ?? "pl")
        if let round, round.canResume { rounds[code] = round }
        else { rounds.removeValue(forKey: code) }
        replace(rounds, defaults: defaults)
    }

}

/// Cooldown applies when selecting a new round, never to retries inside an active round.
enum LearningCooldown {
    /// Learnt phrases come back for a check once a month.
    static let learntHours: Double = 30 * 24

    static func hours(level: Int, defaults: UserDefaults = .standard) -> Double {
        let fallback: Double = level == 1 ? 24 : level == 2 ? 72 : 96
        if level >= 4 { return learntHours }
        guard let value = defaults.object(forKey: "learning.cooldown.level.\(level)") as? Double,
              value.isFinite, value >= 0 else { return fallback }
        return value
    }

    @MainActor static func remainingTime(_ entry: DictionaryEntry, now: Date = .now,
                                         defaults: UserDefaults = .standard) -> TimeInterval? {
        guard let changed = entry.levelChangedAt else { return nil }
        return max(0, changed.addingTimeInterval(hours(level: entry.learningLevel, defaults: defaults) * 3600)
            .timeIntervalSince(now))
    }

    @MainActor static func isReady(_ entry: DictionaryEntry, now: Date = .now,
                                   defaults: UserDefaults = .standard) -> Bool {
        remainingTime(entry, now: now, defaults: defaults) == 0
    }

    static func remainingDescription(seconds: TimeInterval) -> String {
        // Round up so a phrase never displays zero minutes before it is ready.
        let minutes = ceil(max(0, seconds) / 60)
        let days = floor(minutes / 1440)
        let hours = floor(minutes.truncatingRemainder(dividingBy: 1440) / 60)
        let rest = minutes.truncatingRemainder(dividingBy: 60)
        return AppLanguage.format("%dd %dh %dm", Int(days), Int(hours), Int(rest))
    }

    @MainActor static func backfill(_ entries: [DictionaryEntry], now: Date = .now,
                                    save: () throws -> Void) throws {
        let missing = entries.filter { $0.levelChangedAt == nil }
        guard !missing.isEmpty else { return }
        missing.forEach { $0.levelChangedAt = now }
        do { try save() }
        catch { missing.forEach { $0.levelChangedAt = nil }; throw error }
    }
}

// Shared by dictionary counts, filtering and the quick-start pool.
extension DictionaryEntry {
    @MainActor var isReadyForReview: Bool { isLearningEligible && LearningCooldown.isReady(self) }
    /// A learnt phrase whose monthly check is due.
    @MainActor var isLearntCheckDue: Bool { isReviewEligible && learningLevel == 4 && LearningCooldown.isReady(self) }
}
