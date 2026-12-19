import Foundation

struct ExamSession: Decodable, Equatable, Sendable {
    let label: String
    let startDate: String
    let endDate: String
    enum CodingKeys: String, CodingKey { case label, startDate = "start_date", endDate = "end_date" }
}

/// A catalog card. The exam itself is taken on the exam website, not in the app.
struct ExamCatalogEntry: Decodable, Identifiable, Sendable {
    let id: String
    let title: String
    let level: String
    let audience: String
    let session: ExamSession
    var interactiveSectionIDs: [String]? = nil
    var sections: [ExamCatalogSection]? = nil
    var availableSectionIDs: [String] { interactiveSectionIDs ?? sections?.map(\.id).filter { ["listening", "reading", "grammar"].contains($0) } ?? [] }
    var sessionLabel: String { session.label }
    enum CodingKeys: String, CodingKey {
        case id, title, level, audience, session, sections
        case interactiveSectionIDs = "interactive_section_ids"
    }
}

struct ExamCatalogSection: Decodable, Identifiable, Sendable {
    let id: String
}

struct ExamCatalogEnvelope: Decodable, Sendable {
    let schemaVersion: String
    let exams: [ExamCatalogEntry]
    enum CodingKeys: String, CodingKey { case schemaVersion = "schema_version", exams }
}

struct ExamCatalogGroup: Identifiable {
    let level: String
    let audience: String
    let exams: [ExamCatalogEntry]
    var id: String { "\(level)|\(audience)" }

    static func groups(_ entries: [ExamCatalogEntry], search: String = "") -> [Self] {
        let query = search.trimmingCharacters(in: .whitespacesAndNewlines)
        let filtered = entries.filter {
            query.isEmpty || "\($0.title) \($0.level) \($0.session.label)".localizedStandardContains(query)
        }
        let levels = ["A1", "A2", "B1", "B2", "C1", "C2"]
        let buckets = Dictionary(grouping: filtered) { "\($0.level)|\($0.audience)" }
        return buckets.values.compactMap { values in
            guard let first = values.first else { return nil }
            return Self(level: first.level, audience: first.audience, exams: values.sorted {
                if $0.session.startDate != $1.session.startDate { return $0.session.startDate > $1.session.startDate }
                return $0.id < $1.id
            })
        }.sorted {
            if $0.level != $1.level {
                let left = levels.firstIndex(of: $0.level) ?? levels.count
                let right = levels.firstIndex(of: $1.level) ?? levels.count
                return left == right ? $0.level < $1.level : left < right
            }
            return $0.audience < $1.audience
        }
    }
}

enum ExamDisplay {
    static func title(_ sectionID: String) -> String {
        switch sectionID {
        case "listening": "Rozumienie ze słuchu"
        case "reading": "Rozumienie tekstów pisanych"
        case "grammar": "Poprawność gramatyczna"
        default: sectionID
        }
    }
    static func icon(_ sectionID: String) -> String {
        switch sectionID {
        case "listening": "headphones"
        case "reading": "text.book.closed"
        case "grammar": "character.book.closed"
        default: "doc.text"
        }
    }
}

/// Where a catalog card opens on the exam website.
///
/// The base comes from the `ExamWebBaseURL` Info.plist key (build setting `EXAM_WEB_BASE_URL`);
/// in Debug builds the `EXAM_WEB_BASE_URL` environment variable overrides it for a local host.
struct ExamWebConfiguration: Equatable, Sendable {
    static let infoKey = "ExamWebBaseURL"
    static let environmentKey = "EXAM_WEB_BASE_URL"

    let baseURL: URL

    /// The only place that knows the site's exam route. The student route will be `/exams/{id}`.
    static func examPath(encodedID: String) -> String { "/admin/exams/\(encodedID)" }

    init?(baseURL raw: String?) {
        guard let raw = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty,
              let url = URL(string: raw), let scheme = url.scheme?.lowercased(),
              let host = url.host?.lowercased(), !host.isEmpty,
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil else { return nil }
        switch scheme {
        case "https": break
        case "http" where ["127.0.0.1", "localhost"].contains(host): break
        default: return nil
        }
        baseURL = url
    }

    static func resolve(info: [String: Any], environment: [String: String]) -> Self? {
        #if DEBUG
        if let value = environment[environmentKey], !value.trimmingCharacters(in: .whitespaces).isEmpty {
            return Self(baseURL: value)
        }
        #endif
        return Self(baseURL: info[infoKey] as? String)
    }

    static let current = resolve(info: Bundle.main.infoDictionary ?? [:], environment: ProcessInfo.processInfo.environment)

    func examURL(id: String) -> URL? {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove("/")
        guard !id.isEmpty, id != ".", id != "..",
              let encoded = id.addingPercentEncoding(withAllowedCharacters: allowed) else { return nil }
        var base = baseURL.absoluteString
        while base.hasSuffix("/") { base.removeLast() }
        return URL(string: base + Self.examPath(encodedID: encoded))
    }
}
