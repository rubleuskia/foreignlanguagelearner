import CryptoKit
import Foundation
import SwiftData

struct LibraryBackupDocument: Codable {
    let format: String
    let schemaVersion: Int
    let exportedAt: Date
    let dictionary: Data
    let books: [Book]
    let settings: Settings
    let round: LearningRoundState?
    var rounds: [String: LearningRoundState]? = nil
    var activity: [ActivityRecord]? = nil
    let wordExplanations: [WordExplanationCache.Record]

    struct Book: Codable {
        let id: UUID
        let fingerprint: String
        let title: String
        let createdAt: Date
        let sourceLanguage: String
        var lastPosition: Double
        let lastTrackID: String?
        let isCompleted: Bool
        let migrationVersion: Int
        var parts: [LearningPart]
        var tracks: [Track]
        var readingCharacterOffset: Int? = nil
        var sourceLanguageLockedByHistory: Bool? = nil
        var lastPlayedAt: Date? = nil
        var bundledCoverName: String? = nil
        var builtinLibraryID: String? = nil
    }
    struct Track: Codable {
        let id: String
        var lastPosition: Double
        let isCompleted: Bool
        /// The place in the chapter's text left away from the audio; absent while the text followed the audio.
        var readingCharacterOffset: Int? = nil
    }
    struct Settings: Codable {
        var interfaceLanguage: String? = nil
        var activeSourceLanguage: String? = nil
        var newBookSourceLanguage: String? = nil
        let cooldowns: [Double]

        init(defaults: UserDefaults) {
            interfaceLanguage = AppLanguage.resolved(defaults.string(forKey: AppLanguage.key))
            activeSourceLanguage = defaults.string(forKey: SourceLanguage.activeKey)
            newBookSourceLanguage = defaults.string(forKey: SourceLanguage.importKey)
            cooldowns = (1...3).map { LearningCooldown.hours(level: $0, defaults: defaults) }
        }

        func apply(to defaults: UserDefaults) throws {
            if let interfaceLanguage, AppLanguage.supported.contains(interfaceLanguage) {
                defaults.set(interfaceLanguage, forKey: AppLanguage.key)
            }
            if let activeSourceLanguage { defaults.set(SourceLanguage.canonical(activeSourceLanguage), forKey: SourceLanguage.activeKey) }
            if let newBookSourceLanguage, SourceLanguage.isSupported(newBookSourceLanguage) { defaults.set(SourceLanguage.canonical(newBookSourceLanguage), forKey: SourceLanguage.importKey) }
            for (index, hours) in cooldowns.enumerated() {
                defaults.set(hours, forKey: "learning.cooldown.level.\(index + 1)")
            }
        }
    }
}

struct LibraryBackupPreview: Identifiable {
    let id = UUID()
    let document: LibraryBackupDocument
    let dictionary: DictionaryTransferDocument
    let matches: [UUID: UUID]
    let issues: [String]
    var canRestore: Bool { issues.isEmpty }
}

enum LibraryBackupError: LocalizedError {
    case invalid(String)
    var errorDescription: String? {
        if case .invalid(let message) = self { return message }
        return nil
    }
}

@MainActor enum LibraryBackupService {
    nonisolated static let format = "foreign-language-learner.library"
    nonisolated static let maximumBytes = 128 * 1_024 * 1_024

    /// Titles and UUIDs can change on reimport. Match normalized source text and the ordered audio layout (track ids
    /// and the size of each audio file); no source text, subtitle, audio or word-timing file is exported here.
    nonisolated static func fingerprint(_ item: LearningItem) throws -> String {
        let text: String
        if !item.hasText {
            let root = MediaImportService.directory(for: item.id)
            let files = item.tracks.isEmpty ? [item.mediaFilename] : item.tracks.map(\.mediaFilename)
            text = "audio-only:" + (try files.map { name in
                try BookManifestValidator.validatePath(name)
                return try WordAudioTimingFile.audioHash(root.appending(path: name))
            }).joined(separator: ":")
        } else if item.tracks.isEmpty {
            text = item.segments.map(\.text).joined(separator: " ")
        } else {
            let root = MediaImportService.directory(for: item.id)
            let url = root.appending(path: item.transcriptFilename).standardizedFileURL
            guard url.path.hasPrefix(root.standardizedFileURL.path + "/") else {
                throw LibraryBackupError.invalid(AppLanguage.format("Invalid transcript path for %@.", item.title))
            }
            text = try String(contentsOf: url, encoding: .utf8)
        }
        struct Identity: Encodable {
            let text: String
            let audioBytes: [Int]
            let trackIDs: [String]
        }
        let identity = Identity(text: try BookTextNormalization.normalize(text),
            audioBytes: try audioBytes(item), trackIDs: item.tracks.map(\.id))
        let encoder = JSONEncoder(); encoder.outputFormatting = .sortedKeys
        return SHA256.hash(data: try encoder.encode(identity)).map { String(format: "%02x", $0) }.joined()
    }

    /// The size of each audio file, in track order. Decoded durations are no identity: AVFoundation counts the frames
    /// of an MP3 without a Xing header while Android estimates from the bitrate, and the two differ by a frame or more
    /// for the same file. A byte count is the same on every platform and costs one stat.
    nonisolated private static func audioBytes(_ item: LearningItem) throws -> [Int] {
        let root = MediaImportService.directory(for: item.id)
        let files = item.tracks.isEmpty ? (item.mediaFilename.isEmpty ? [] : [item.mediaFilename]) : item.tracks.map(\.mediaFilename)
        return try files.map { name in
            try BookManifestValidator.validatePath(name)
            guard let size = try? FileManager.default.attributesOfItem(atPath: root.appending(path: name).path)[.size] as? Int else {
                throw LibraryBackupError.invalid(AppLanguage.format("Missing audio file %@ for %@.", name, item.title))
            }
            return size
        }
    }

    /// The fingerprint for a backup being written: a file that cannot be read is reported with the book it belongs to.
    nonisolated private static func exportedFingerprint(_ item: LearningItem) throws -> String {
        do { return try fingerprint(item) }
        catch let error as LibraryBackupError { throw error }
        catch let error as CancellationError { throw error }
        catch { throw LibraryBackupError.invalid(AppLanguage.format("Cannot read the files of %@.", item.title)) }
    }

    /// Hashes book text and audio and encodes the whole library, so callers run it off the main actor
    /// on a context of its own (see `exportInBackground`).
    nonisolated static func export(context: ModelContext, defaults: UserDefaults = .standard,
                       cacheURL: URL? = WordExplanationCache.defaultFile) throws -> DictionaryJSONFile {
        try context.save()
        let items = try context.fetch(FetchDescriptor<LearningItem>())
        let entries = try context.fetch(FetchDescriptor<DictionaryEntry>())
        try Task.checkCancellation()
        let dictionary = try DictionaryTransferService.export(entries: entries, includeContext: true,
            readingWords: ReadingKnowledge.words(context: context))
        let books = try items.map { item in
            try Task.checkCancellation()
            return LibraryBackupDocument.Book(id: item.id, fingerprint: try exportedFingerprint(item), title: item.title,
                createdAt: item.createdAt, sourceLanguage: item.sourceLanguageCode,
                lastPosition: item.lastPosition, lastTrackID: item.lastTrackID,
                isCompleted: item.isBookCompleted, migrationVersion: item.readingVocabularyMigrationVersion,
                parts: item.parts, tracks: item.tracks.map {
                    .init(id: $0.id, lastPosition: $0.lastPosition, isCompleted: $0.isCompleted,
                          readingCharacterOffset: $0.readingCharacterOffset)
                }, readingCharacterOffset: item.readingCharacterOffset,
                sourceLanguageLockedByHistory: item.sourceLanguageLockedByHistory,
                lastPlayedAt: item.lastPlayedAt, bundledCoverName: item.bundledCoverName,
                builtinLibraryID: item.builtinLibraryID)
        }
        let languages = Dictionary(uniqueKeysWithValues: entries.map { ($0.id, $0.sourceLanguageCode) })
        let savedRound = LearningRoundCheckpoint.load(defaults: defaults)
        // Without its deleted phrases a round may have no answers left, and such a round is not saved anywhere.
        func resumable(_ round: LearningRoundState) -> LearningRoundState? {
            LearningRoundCheckpoint.validated(round, languagesByID: languages).flatMap { $0.canResume ? $0 : nil }
        }
        let round = savedRound.flatMap(resumable)
        var document = LibraryBackupDocument(format: format, schemaVersion: 1, exportedAt: .now,
            dictionary: dictionary.data, books: books, settings: .init(defaults: defaults), round: round,
            wordExplanations: try WordExplanationCache.backupRecords(at: cacheURL))
        document.rounds = LearningRoundCheckpoint.all(defaults: defaults).compactMapValues(resumable)
        if let legacy = round, let code = legacy.sourceLanguage {
            document.rounds?[code] = legacy
        }
        document.activity = try context.fetch(FetchDescriptor<UserActivityEvent>()).map(\.record)
        try Task.checkCancellation()
        let data = try encode(document)
        try Task.checkCancellation()
        _ = try decode(data)
        return .init(data: data)
    }

    /// Saves pending edits on the caller's context, then builds the backup on a separate context in the background.
    static func exportInBackground(context: ModelContext) async throws -> DictionaryJSONFile {
        try context.save()
        return try await ProfileStoreReads.run(context.container, priority: .userInitiated) {
            try LibraryBackupService.export(context: $0)
        }
    }

    nonisolated static func encode(_ document: LibraryBackupDocument) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        encoder.dateEncodingStrategy = .millisecondsSince2001
        return try encoder.encode(document)
    }

    nonisolated static func decode(_ data: Data) throws -> LibraryBackupDocument {
        guard data.count <= maximumBytes else { throw LibraryBackupError.invalid("Library backup exceeds 128 MiB.") }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .millisecondsSince2001
        let document: LibraryBackupDocument
        do { document = try decoder.decode(LibraryBackupDocument.self, from: data) }
        catch is DecodingError { throw LibraryBackupError.invalid("Unreadable library backup.") }
        guard document.format == format, document.schemaVersion == 1 else {
            throw LibraryBackupError.invalid("Unsupported library backup format or version.")
        }
        _ = try DictionaryTransferService.decode(document.dictionary)
        guard document.books.count <= 10_000,
              Set(document.books.map(\.id)).count == document.books.count,
              document.settings.cooldowns.count == 3,
              document.settings.cooldowns.allSatisfy({ $0.isFinite && $0 >= 0 }),
              document.wordExplanations.count <= 200,
              Set(document.wordExplanations.map(\.key)).count == document.wordExplanations.count else {
            throw LibraryBackupError.invalid("Invalid library backup settings or identities.")
        }
        if let language = document.settings.activeSourceLanguage,
           (try? VocabularyTokenizer.language(language)) == nil {
            throw LibraryBackupError.invalid("Invalid active source language preference.")
        }
        if let language = document.settings.interfaceLanguage, !AppLanguage.supported.contains(language) {
            throw LibraryBackupError.invalid("Invalid interface language preference.")
        }
        if let language = document.settings.newBookSourceLanguage, !SourceLanguage.isSupported(language) {
            throw LibraryBackupError.invalid("Invalid new-book source language preference.")
        }
        if let activity = document.activity {
            guard activity.count <= 500_000, Set(activity.map(\.id)).count == activity.count,
                  activity.allSatisfy({ $0.isValid && SourceLanguage.canonical($0.language) == $0.language }) else {
                throw LibraryBackupError.invalid("Invalid activity history.")
            }
        }
        for record in document.wordExplanations {
            guard validHash(record.key), (try? record.value.validated()) != nil else {
                throw LibraryBackupError.invalid("Invalid word explanation in the backup.")
            }
        }
        // Checkpoints are disposable; invalid or mixed-language legacy rounds are dropped on restore.
        // Dictionary levels and the rest of a compatible backup remain recoverable.
        if let rounds = document.rounds, rounds.count > 256 {
            throw LibraryBackupError.invalid("Too many language training checkpoints.")
        }
        for book in document.books {
            guard validHash(book.fingerprint), !book.title.isEmpty, !book.sourceLanguage.isEmpty,
                  book.lastPosition.isFinite, book.lastPosition >= 0,
                  book.lastPlayedAt.map { $0.timeIntervalSince1970.isFinite } ?? true,
                  (book.readingCharacterOffset ?? 0) >= 0,
                  book.bundledCoverName.map { BookCoverService.bundled.contains($0) } ?? true,
                  (0...1).contains(book.migrationVersion),
                  Set(book.tracks.map(\.id)).count == book.tracks.count,
                  book.lastTrackID == nil || book.tracks.contains(where: { $0.id == book.lastTrackID }),
                  book.tracks.allSatisfy({ !$0.id.isEmpty && $0.lastPosition.isFinite && $0.lastPosition >= 0
                      && ($0.readingCharacterOffset ?? 0) >= 0 }),
                  Set(book.parts.map(\.id)).count == book.parts.count,
                  book.parts.allSatisfy({ $0.start.isFinite && $0.end.isFinite && $0.start >= 0 && $0.end > $0.start
                      && $0.lastPosition.isFinite && $0.lastPosition >= $0.start && $0.lastPosition <= $0.end }) else {
                throw LibraryBackupError.invalid(AppLanguage.format("Invalid book progress: %@", book.title))
            }
        }
        return document
    }

    nonisolated private static func validHash(_ value: String) -> Bool {
        value.utf8.count == 64 && value.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }

    /// What makes an activity event the same event: everything but `reverted` and, for time events, the seconds.
    /// The date counts at the precision of the file, which rounds it to the nearest millisecond.
    nonisolated static func activityIdentity(_ record: ActivityRecord) -> ActivityRecord {
        var identity = record
        identity.reverted = false
        identity.date = record.date.roundedToMilliseconds
        if identity.kind == "time" { identity.seconds = 0 }
        return identity
    }

    /// The saved positions in terms of the durations this device decoded (`DecodedDuration`), or nil when they belong to
    /// other audio. A position past the end becomes the end, and a finished chapter stays finished: its position is the
    /// end of the file here, whichever platform measured the longer file.
    nonisolated static func aligned(_ book: LibraryBackupDocument.Book, to item: LearningItem) -> LibraryBackupDocument.Book? {
        let local = item.tracks, duration = item.duration
        guard book.tracks.map(\.id) == local.map(\.id) else { return nil }
        var result = book
        for (index, saved) in book.tracks.enumerated() {
            let end = local[index].duration
            guard let position = DecodedDuration.clamped(saved.lastPosition, to: end) else { return nil }
            let finished = saved.isCompleted && saved.lastPosition >= end - DecodedDuration.tolerance
            result.tracks[index].lastPosition = finished ? end : position
        }
        // The position on the timeline of the whole book is the position in the last track after the tracks before it.
        // Both the sum and its error grow with every track, so it is added up again from the durations here; a position
        // that is not such a sum is kept.
        let tolerance = DecodedDuration.tolerance * Double(max(1, local.count))
        guard let position = DecodedDuration.clamped(book.lastPosition, to: duration, tolerance: tolerance) else { return nil }
        result.lastPosition = position
        if let last = result.tracks.firstIndex(where: { $0.id == book.lastTrackID }) {
            let sum = local[..<last].reduce(0) { $0 + $1.duration } + result.tracks[last].lastPosition
            if abs(sum - book.lastPosition) <= tolerance { result.lastPosition = min(sum, duration) }
        }
        // The last part ends where the file ends; the boundaries between parts are cue times and stay.
        for (index, part) in book.parts.enumerated() {
            guard let clamped = DecodedDuration.clamped(part.end, to: duration) else { return nil }
            let isLast = index == book.parts.count - 1
            let end = isLast && part.end >= duration - DecodedDuration.tolerance ? duration : clamped
            guard end > part.start else { continue }
            result.parts[index].end = end
            result.parts[index].lastPosition = part.lastPosition == part.end ? end : min(part.lastPosition, end)
        }
        return result
    }

    static func preview(_ document: LibraryBackupDocument, context: ModelContext) throws -> LibraryBackupPreview {
        let items = try context.fetch(FetchDescriptor<LearningItem>())
        var indexed: [String: [LearningItem]] = [:]
        for item in items {
            if let key = try? fingerprint(item) { indexed[key, default: []].append(item) }
        }
        var matches: [UUID: UUID] = [:]
        var issues: [String] = []
        var used = Set<UUID>()
        for book in document.books {
            let candidates = (indexed[book.fingerprint] ?? []).filter { SourceLanguage.canonical($0.sourceLanguageCode) == SourceLanguage.canonical(book.sourceLanguage) }
            let exact = candidates.first { $0.id == book.id }
            guard let match = exact ?? (candidates.count == 1 ? candidates.first : nil),
                  used.insert(match.id).inserted else {
                issues.append(AppLanguage.format(candidates.isEmpty
                    ? "%@: import this book first" : "%@: multiple copies; keep one matching copy", book.title))
                continue
            }
            guard aligned(book, to: match) != nil else {
                issues.append(AppLanguage.format("%@: saved positions do not match this edition", book.title))
                continue
            }
            matches[book.id] = match.id
        }
        let dictionary = try DictionaryTransferService.decode(document.dictionary)
        let local = Dictionary(grouping: try context.fetch(FetchDescriptor<DictionaryEntry>()), by: \.id)
        for entry in dictionary.entries {
            if let candidates = local[entry.id], candidates.count != 1 || candidates.contains(where: {
                $0.text != entry.text || $0.sourceLanguageCode != entry.sourceLanguage || $0.targetLanguageCode != entry.targetLanguage
            }) { issues.append(AppLanguage.format("Conflicting dictionary identity: %@", entry.text)) }
        }
        return .init(document: document, dictionary: dictionary, matches: matches, issues: issues)
    }

    static func restore(_ preview: LibraryBackupPreview, context: ModelContext,
                        defaults: UserDefaults = .standard, cacheURL: URL? = WordExplanationCache.defaultFile,
                        save: (ModelContext) throws -> Void = { try $0.save() }) throws -> [DictionaryEntry] {
        // Revalidate portable data and current identities at Apply time.
        let document = try decode(encode(preview.document))
        let fresh = try self.preview(document, context: context)
        guard fresh.canRestore, fresh.matches == preview.matches else {
            throw LibraryBackupError.invalid("Library changed. Import the matching books and review the backup again.")
        }
        try context.save()
        let existingActivity = Dictionary(uniqueKeysWithValues: try context.fetch(FetchDescriptor<UserActivityEvent>()).map { ($0.id, $0.record) })
        for incoming in document.activity ?? [] {
            if let existing = existingActivity[incoming.id] {
                guard activityIdentity(existing) == activityIdentity(incoming) else {
                    throw LibraryBackupError.invalid("Conflicting activity identity.")
                }
            }
        }
        let items = try context.fetch(FetchDescriptor<LearningItem>())
        let byID = Dictionary(uniqueKeysWithValues: items.map { ($0.id, $0) })
        let rollback = items.map { item in
            (item, item.title, item.createdAt, item.sourceLanguageCode, item.lastPosition, item.lastTrackID,
             item.isBookCompleted, item.readingVocabularyMigrationVersion, item.parts, item.tracks,
             item.readingCharacterOffset, item.sourceLanguageLockedByHistory, item.lastPlayedAt, item.bundledCoverName, item.builtinLibraryID)
        }
        let oldCache = try cacheURL.flatMap { FileManager.default.fileExists(atPath: $0.path) ? try Data(contentsOf: $0) : nil }
        let incomingIDs = Set(fresh.dictionary.entries.map(\.id))
        let dictionaryPreview = DictionaryTransferService.preview(document: fresh.dictionary, mode: .restore,
            existing: try context.fetch(FetchDescriptor<DictionaryEntry>()), existingVocabulary: try ReadingKnowledge.words(context: context))
        let incomingLanguages = Dictionary(uniqueKeysWithValues: fresh.dictionary.entries.map { ($0.id, $0.sourceLanguage) })
        var rounds = LearningRoundCheckpoint.all(defaults: defaults)
        let incomingRounds = (document.rounds.map { Array($0.values) } ?? []) + (document.round.map { [$0] } ?? [])
        var discardedCheckpoint = false
        for incoming in incomingRounds {
            if let valid = LearningRoundCheckpoint.validated(incoming, languagesByID: incomingLanguages), let code = valid.sourceLanguage {
                rounds[code] = valid
            } else { discardedCheckpoint = true }
        }
        do {
            try WordExplanationCache.restoreRecords(document.wordExplanations, at: cacheURL)
            let pending = try DictionaryTransferService.apply(dictionaryPreview, context: context, commitSave: { context in
                for book in document.books {
                    guard let id = fresh.matches[book.id], let item = byID[id], let book = aligned(book, to: item) else { continue }
                    item.title = book.title; item.createdAt = book.createdAt
                    item.sourceLanguageCode = book.sourceLanguage; item.lastPosition = book.lastPosition
                    item.lastTrackID = book.lastTrackID; item.isBookCompleted = book.isCompleted
                    item.readingVocabularyMigrationVersion = book.migrationVersion
                    if let offset = book.readingCharacterOffset { item.readingCharacterOffset = offset }
                    if let locked = book.sourceLanguageLockedByHistory { item.sourceLanguageLockedByHistory = locked }
                    if let lastPlayedAt = book.lastPlayedAt { item.lastPlayedAt = lastPlayedAt }
                    if let cover = book.bundledCoverName { item.bundledCoverName = cover }
                    // The mark of a catalog book the device already has is kept: a file that names another catalog book
                    // would move a book closed after Premium (`CatalogBookLock`) to a free one.
                    if item.builtinLibraryID == nil, let libraryID = book.builtinLibraryID { item.builtinLibraryID = libraryID }
                    item.parts = book.parts
                    item.tracks = item.tracks.map { track in
                        var value = track
                        if let saved = book.tracks.first(where: { $0.id == track.id }) {
                            value.lastPosition = saved.lastPosition; value.isCompleted = saved.isCompleted
                            // Together with the audio, also when the file has no place: the text followed the audio then.
                            value.readingCharacterOffset = saved.readingCharacterOffset
                        }
                        return value
                    }
                }
                for entry in try context.fetch(FetchDescriptor<DictionaryEntry>()) where incomingIDs.contains(entry.id) {
                    if let id = fresh.matches[entry.sourceItemID] { entry.sourceItemID = id }
                    if let old = entry.localSourceItemID, let id = fresh.matches[old] { entry.localSourceItemID = id }
                }
                // Merge growing time records and undo tombstones without duplicating history. The event takes the date
                // from the file like its phrase does: undo finds the event by the date the phrase changed its level.
                let localEvents = Dictionary(uniqueKeysWithValues: try context.fetch(FetchDescriptor<UserActivityEvent>()).map { ($0.id, $0) })
                for record in document.activity ?? [] {
                    if let local = localEvents[record.id] {
                        local.reverted = local.reverted || record.reverted
                        local.date = record.date
                        if record.kind == "time" { local.seconds = max(local.seconds, record.seconds) }
                    } else {
                        context.insert(UserActivityEvent(record))
                    }
                }
                try save(context)
            })
            try document.settings.apply(to: defaults)
            LearningRoundCheckpoint.replace(rounds, defaults: defaults)
            if discardedCheckpoint {
                defaults.set("An imported unfinished round could not be resumed because its phrases are missing or use different source languages. Restored learning levels are preserved.", forKey: LearningRoundCheckpoint.recoveryKey)
            }
            return pending
        } catch {
            context.rollback()
            for (item, title, created, language, position, track, complete, migration, parts, tracks, offset, locked, lastPlayedAt, cover, libraryID) in rollback {
                item.title = title; item.createdAt = created; item.sourceLanguageCode = language
                item.lastPosition = position; item.lastTrackID = track; item.isBookCompleted = complete
                item.readingVocabularyMigrationVersion = migration; item.parts = parts; item.tracks = tracks
                item.readingCharacterOffset = offset; item.sourceLanguageLockedByHistory = locked
                item.lastPlayedAt = lastPlayedAt; item.bundledCoverName = cover
                item.builtinLibraryID = libraryID
            }
            if let cacheURL {
                if let oldCache { try? oldCache.write(to: cacheURL, options: .atomic) }
                else { try? FileManager.default.removeItem(at: cacheURL) }
            }
            throw error
        }
    }
}
