import Foundation

/// How the book reader shows the automatic sentence translations of a page. See `docs/PARALLEL_TEXT.md`.
enum ParallelTextMode: String, CaseIterable, Sendable {
    case off
    case tap
    case under
    case columns

    var title: String {
        switch self {
        case .off: "Off"
        case .tap: "On tap"
        case .under: "Under the sentence"
        case .columns: "Two columns"
        }
    }

    /// What the mode does with the page, under its name in the "Aa" menu.
    var explanation: String {
        switch self {
        case .off: "No automatic translation"
        case .tap: "Tap a word to see the translation"
        case .under: "The translation is always on the page"
        case .columns: "The text on the left, the translation on the right"
        }
    }

    var systemImage: String {
        switch self {
        case .off: "text.page.slash"
        case .tap: "hand.tap"
        case .under: "text.line.first.and.arrowtriangle.forward"
        case .columns: "rectangle.split.2x1"
        }
    }

    /// Modes other than `off` translate the visible page automatically.
    var translates: Bool { self != .off }

    /// Modes that reserve space on the page for the translations.
    var drawsOnPage: Bool { self == .under || self == .columns }

    /// How the page is drawn. Two columns need room; a narrow reader shows the same translations under the sentences. A phone on
    /// its side has width and only a few lines of height, so there it is the other way round. The saved mode stays as chosen.
    func effective(forWidth width: CGFloat, phoneOnItsSide: Bool = false) -> ParallelTextMode {
        guard drawsOnPage else { return self }
        if width < ParallelTextSettings.columnsMinimumWidth { return .under }
        return phoneOnItsSide ? .columns : self
    }
}

/// The per-book mode and the device-wide options of parallel text, stored in `UserDefaults` like the
/// other `reader.*` preferences (they are device settings, not profile data).
enum ParallelTextSettings {
    static let onlyNewWordsKey = "reader.parallel-text.only-new-words"
    static let audioFirstKey = "reader.parallel-text.audio-first"
    static let prefetchKey = "reader.parallel-text.prefetch"
    /// Pages translated ahead of the visible one when "Translate ahead" is on.
    static let prefetchPages = 3
    static let columnsMinimumWidth: CGFloat = 600

    struct Options: Equatable, Sendable {
        var onlyNewWords = true
        var audioFirst = false
        var prefetch = false

        static func current(_ defaults: UserDefaults = .standard) -> Options {
            Options(onlyNewWords: defaults.object(forKey: onlyNewWordsKey) as? Bool ?? true,
                    audioFirst: defaults.object(forKey: audioFirstKey) as? Bool ?? false,
                    prefetch: defaults.object(forKey: prefetchKey) as? Bool ?? false)
        }
    }

    static func modeKey(for itemID: UUID) -> String { "reader.parallel-text.\(itemID.uuidString)" }

    static func mode(for itemID: UUID, defaults: UserDefaults = .standard) -> ParallelTextMode {
        defaults.string(forKey: modeKey(for: itemID)).flatMap(ParallelTextMode.init(rawValue:)) ?? .off
    }

    static func setMode(_ mode: ParallelTextMode, for itemID: UUID, defaults: UserDefaults = .standard) {
        if mode == .off { defaults.removeObject(forKey: modeKey(for: itemID)) }
        else { defaults.set(mode.rawValue, forKey: modeKey(for: itemID)) }
    }
}
