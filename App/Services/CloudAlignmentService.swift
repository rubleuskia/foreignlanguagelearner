import Foundation

struct CloudAlignmentJob: Codable, Identifiable, Sendable {
    let job_id: String
    let title: String
    let language: String
    let status: String
    let progress: Int
    let error_code: String?
    /// Own files only: the id of the book, which the import of the result repeats when it asks for the book's place.
    var personal_book_id: UUID? = nil
    /// Own files that failed with `CATALOG_BOOK`: the prepared catalog book they are.
    var catalog_book_id: String? = nil
    var created_at: Int? = nil
    /// Own files only: the bytes the book holds of the person's cloud storage, its upload and its result together.
    var stored_bytes: Int64? = nil
    /// Waiting jobs: the place among the jobs waiting for an alignment server, 1 being the next to start.
    var queue_position: Int? = nil
    /// Waiting jobs: every alignment server is processing another book.
    var workers_busy: Bool? = nil
    /// Jobs owed processing: the server's estimate of the seconds until the result, waiting included.
    var remaining_seconds: Int? = nil
    var id: String { job_id }
    var terminal: Bool { ["succeeded", "succeeded_with_review", "failed"].contains(status) }
    var succeeded: Bool { status == "succeeded" || status == "succeeded_with_review" }
    /// The server found that the uploaded audio is a prepared catalog book. Nothing was synchronized, and sending the files
    /// again would end the same way.
    static let catalogBookCode = "CATALOG_BOOK"
    var isCatalogBook: Bool { error_code == Self.catalogBookCode }
    var statusText: String {
        if isCatalogBook { return CloudAlignmentService.message(for: Self.catalogBookCode) }
        if status == "queued", let position = queue_position {
            if workers_busy == true {
                return AppLanguage.format("All alignment servers are busy. Your book is #%d in the queue.", position)
            }
            if position > 1 { return AppLanguage.format("Waiting in queue: #%d", position) }
        }
        let message = switch status {
        case "awaiting_upload": "Ready to upload"
        case "uploaded": "Artifacts uploaded"
        case "queued": "Waiting in queue"
        case "downloading": "Loading artifacts"
        case "preparing": "Preparing audio and text"
        case "aligning": "Aligning book"
        case "validating": "Checking alignment"
        case "publishing": "Saving synchronized book"
        case "succeeded": "Alignment complete"
        case "succeeded_with_review": "Alignment complete — review recommended"
        case "failed": "Alignment failed"
        default: "Checking status"
        }
        return AppLanguage.text(message)
    }
    /// "About 1 h 20 min left" while the job is owed processing and the server has an estimate.
    var remainingText: String? {
        guard !terminal, let seconds = remaining_seconds else { return nil }
        return AppLanguage.format("About %@ left", Self.duration(seconds))
    }
    /// The status and, when known, the time left, for one-line rows.
    var statusLine: String { [statusText, remainingText].compactMap { $0 }.joined(separator: " · ") }
    /// A rounded-up duration in the interface language: minutes below an hour, hours and minutes below a day, then days and hours.
    static func duration(_ seconds: Int) -> String {
        let formatter = DateComponentsFormatter()
        var calendar = Calendar(identifier: .gregorian)
        calendar.locale = Locale(identifier: AppLanguage.current)
        formatter.calendar = calendar
        formatter.unitsStyle = .short
        formatter.maximumUnitCount = 2
        let minutes = max(1, (seconds + 59) / 60)
        formatter.allowedUnits = minutes < 24 * 60 ? [.hour, .minute] : [.day, .hour]
        return formatter.string(from: TimeInterval(minutes * 60)) ?? "\(minutes) min"
    }
}

/// `GET /v1/book-alignments/usage`: what the person has used of the limits on synchronizing own files. Without Premium the
/// limits are those Premium gives, and the storage is what the cloud still holds.
struct AlignmentUsage: Decodable, Sendable, Equatable {
    /// `used` may pass `limit`: the result of the last book is stored on top.
    struct Used: Decodable, Sendable, Equatable { let limit: Int64; let used: Int64 }
    /// Audio seconds synchronized this UTC month.
    let audioSeconds: Used
    /// Books sent this UTC day.
    let jobsToday: Used
    /// Bytes of uploads and results in the cloud.
    let storageBytes: Used
    /// Unix seconds of the start of the next UTC month, when the hours start again.
    let hoursResetAt: Int
    enum CodingKeys: String, CodingKey {
        case audioSeconds = "audio_seconds", jobsToday = "jobs_today", storageBytes = "storage_bytes", hoursResetAt = "hours_reset_at"
    }

    /// "3.5": the hours used, to one decimal place, in the interface language.
    var hoursUsedText: String {
        (Double(audioSeconds.used) / 3600).formatted(.number.precision(.fractionLength(0...1)).locale(Locale(identifier: AppLanguage.current)))
    }
    var hoursLimit: Int { Int(audioSeconds.limit / 3600) }
    /// A size as the backend counts it, in units of 1000, in the interface language.
    static func size(_ bytes: Int64) -> String {
        bytes.formatted(.byteCount(style: .decimal, spellsOutZero: false).locale(Locale(identifier: AppLanguage.current)))
    }
}

/// What the backend says about the person's storage in the cloud; the screens answer it with the list of the books kept there.
enum CloudStorageProblem: Error, LocalizedError, Equatable {
    /// `403 STORAGE_LIMIT_REACHED`: a new upload does not fit.
    case full
    /// `409 ALIGNMENT_IN_PROGRESS` to a deletion: the book waits for a worker or is being synchronized.
    case inProgress
    var errorDescription: String? {
        AppLanguage.text(self == .full ? "Your cloud storage is full. Delete a book from the cloud to upload a new one."
                         : "A book that is being synchronized cannot be deleted yet.")
    }
}

actor CloudAlignmentService {
    private let authentication: AccountSession
    private let client: any ContextAnalysisHTTPClient
    private let session: URLSession
    /// Puts a file at an address of the artifacts bucket and returns the status.
    typealias FileUpload = @Sendable (URLRequest, URL) async throws -> Int
    private let send: FileUpload
    private let downloads: BookDownloadService
    private let baseURL: URL
    init(authentication: AccountSession = .shared, baseURL: URL = BuiltinLibraryService.baseURL,
         client: any ContextAnalysisHTTPClient = URLSessionContextAnalysisHTTPClient(
            session: URLSession(configuration: .ephemeral)), downloads: BookDownloadService = .shared, send: FileUpload? = nil) {
        self.authentication = authentication; self.client = client; self.baseURL = baseURL
        self.downloads = downloads
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForResource = Self.uploadTimeout
        let session = URLSession(configuration: config, delegate: S3RedirectPolicy(), delegateQueue: nil)
        self.session = session
        self.send = send ?? { request, file in
            (try await session.upload(for: request, fromFile: file).1 as? HTTPURLResponse)?.statusCode ?? 0
        }
    }
    deinit { session.invalidateAndCancel() }
    /// For the whole upload of one archive. The largest one, 2 GB, takes six hours at about 0.75 Mbit/s; a connection that
    /// stops moving ends earlier, by the request timeout.
    static let uploadTimeout: TimeInterval = 6 * 3600
    struct Jobs: Decodable { let jobs: [CloudAlignmentJob]; let cursor: String? }
    private struct Failure: Decodable { struct Detail: Decodable { let code: String }; let error: Detail }
    private struct Upload: Decodable { let url: URL; let headers: [String: String] }
    private struct Deleted: Decodable { let deleted: Bool }
    /// `refusal` gives a code of the backend a meaning of its own for this request.
    func request<T: Decodable>(_ path: String, method: String = "GET", body: Data? = nil,
                               key: String? = nil, cursor: String? = nil,
                               refusal: (@Sendable (String) -> (any Error)?)? = nil) async throws -> T {
        var lease = try await authentication.lease()
        func send(_ token: String) async throws -> (Data, HTTPURLResponse) {
            var components = URLComponents(url: baseURL.appending(path: path), resolvingAgainstBaseURL: false)!
            if let cursor { components.queryItems = [URLQueryItem(name: "cursor", value: cursor)] }
            var request = URLRequest(url: components.url!)
            request.httpMethod = method; request.httpBody = body; request.timeoutInterval = 25
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            if let key { request.setValue(key, forHTTPHeaderField: "Idempotency-Key") }
            return try await client.data(for: request)
        }
        var (data, response) = try await send(lease.token)
        try await authentication.validate(lease)
        if response.statusCode == 401 {
            lease = try await authentication.lease(rejected: lease)
            (data, response) = try await send(lease.token)
            try await authentication.validate(lease)
        }
        if response.statusCode == 401 { throw AccountSessionError.signInRequired }
        guard response.statusCode == 200 else {
            let code = (try? JSONDecoder().decode(Failure.self, from: data))?.error.code ?? "HTTP_\(response.statusCode)"
            if let error = refusal?(code) { throw error }
            if let limit = LibraryLimit(code: code) { throw limit }
            if let problem = PurchaseProblem(code: code) { throw problem }
            if code == "STORAGE_LIMIT_REACHED" { throw CloudStorageProblem.full }
            if response.statusCode == 403 { throw AccountSessionError.denied }
            throw CloudAlignmentFiles.invalid(Self.message(for: code, unknown: Self.unavailable(path)))
        }
        return try JSONDecoder().decode(T.self, from: data)
    }
    /// A route that needs no account: nothing that names the learner is sent.
    func anonymous<T: Decodable>(_ path: String, cursor: String? = nil) async throws -> T {
        var components = URLComponents(url: baseURL.appending(path: path), resolvingAgainstBaseURL: false)!
        if let cursor { components.queryItems = [URLQueryItem(name: "cursor", value: cursor)] }
        var request = URLRequest(url: components.url!)
        request.timeoutInterval = 25
        let (data, response) = try await client.data(for: request)
        guard response.statusCode == 200 else {
            let code = (try? JSONDecoder().decode(Failure.self, from: data))?.error.code ?? "HTTP_\(response.statusCode)"
            throw CloudAlignmentFiles.invalid(Self.message(for: code, unknown: Self.unavailable(path)))
        }
        return try JSONDecoder().decode(T.self, from: data)
    }
    func jobs() async throws -> [CloudAlignmentJob] {
        #if DEBUG
        if CloudResultUIFixture.enabled { return [CloudResultUIFixture.job] }
        #endif
        var jobs: [CloudAlignmentJob] = [], cursor: String?
        repeat {
            let page: Jobs = try await request("v1/book-alignments", cursor: cursor)
            jobs += page.jobs; cursor = page.cursor
        } while cursor != nil
        return jobs.sorted { ($0.created_at ?? 0, $0.id) > ($1.created_at ?? 0, $1.id) }
    }
    /// What the person has used of the hours, the books of the day and the storage.
    func usage() async throws -> AlignmentUsage { try await request("v1/book-alignments/usage") }
    /// Removes the book and every version of its files from the cloud and frees its storage. The book on the device is not
    /// touched. Repeating it after a failure is harmless.
    func delete(_ id: String) async throws {
        let _: Deleted = try await request("v1/book-alignments/\(id)", method: "DELETE") { code in
            code == "ALIGNMENT_IN_PROGRESS" ? CloudStorageProblem.inProgress : nil
        }
    }
    /// Shown before own files leave the device. The artifacts bucket (`BookStorage`) has no expiry: the files stay until the
    /// account is deleted, which erases every version of them.
    nonisolated static let uploadNotice = "Your audio and text are sent to our server to be synchronized. They are kept there until you delete them or your account. Upload only files you have the right to use."

    /// `catalog` marks an import from the catalog, where the learner chooses no files and the limits are the worker's.
    /// What to say about an answer without a code of its own: this service also loads the catalog, which is not alignment.
    nonisolated private static func unavailable(_ path: String) -> String {
        path.hasPrefix("v1/catalog/") ? "The catalog is temporarily unavailable. Please try again later." : alignmentUnavailable
    }
    nonisolated private static let alignmentUnavailable = "Cloud alignment is temporarily unavailable. Please try again."
    nonisolated static func message(for code: String, catalog: Bool = false, unknown: String? = nil) -> String {
        let text = switch code {
        case "INPUT_TOO_LARGE" where catalog: "This book is too large to import."
        case "INPUT_TOO_LARGE": "Audio and text together exceed 2 GB. Choose smaller files."
        // The audio turned out longer than the Premium hours left; a refused request is `LibraryLimit.alignmentHours`.
        case "ALIGNMENT_HOURS_LIMIT": "This book is longer than the synchronization hours left this month. New hours start on the 1st."
        case "DOWNLOAD_LIMIT_REACHED": "You have reached today's download limit. Try again tomorrow."
        case "TRACK_LIMIT_EXCEEDED": "This book has more than 500 audio files, which is the current limit."
        case "ALIGNMENT_IN_PROGRESS": "Another book is being synchronized. Start this one when it is finished."
        case "ALIGNMENT_DAILY_LIMIT": "Too many synchronization requests today. Try again tomorrow."
        case "SOURCE_CHANGED": "The source book changed. Refresh the catalog before trying again."
        case "BOOK_NOT_PREPARED": "This book is not ready yet. Refresh the catalog and choose another one."
        case "SOURCE_UNAVAILABLE": "The source file is unavailable. Try again later."
        case "CHECKSUM_MISMATCH": "The uploaded file failed verification. Upload it again."
        case "RESULT_EXPIRED": "The result has expired. Create a new alignment."
        case "INVALID_TEXT": "Could not read the book text. Use matching UTF-8 TXT or EPUB."
        case "INVALID_AUDIO": "Could not decode the audio. Use valid MP3, M4A or WAV tracks."
        case "INVALID_ARCHIVE": "The uploaded files are damaged. Choose them again."
        case "ALIGNMENT_FAILED", "INVALID_TIMINGS": "Could not align this book. Check that the narration matches the complete text."
        case "UPLOAD_NOT_FOUND": "The upload is incomplete. Upload the artifacts again."
        case "STATE_CHANGED", "INVALID_STATE": "The request changed. Refresh its status."
        case CloudAlignmentJob.catalogBookCode: "This book is already in the catalog, with its audio and text synchronized."
        default: unknown ?? alignmentUnavailable
        }
        return AppLanguage.text(text)
    }
    /// `work` takes several requests, and all of them belong to the account that is signed in now.
    nonisolated func forOneAccount(_ work: @MainActor @Sendable () async throws -> Void) async throws {
        try await authentication.keepingSession(work)
    }
    func status(_ id: String) async throws -> CloudAlignmentJob {
        #if DEBUG
        if CloudResultUIFixture.enabled { return CloudResultUIFixture.job }
        #endif
        return try await request("v1/book-alignments/\(id)")
    }
    func create(title: String, language: String, package: CloudAlignmentFiles.Package, key: String) async throws -> CloudAlignmentJob {
        let body = try JSONSerialization.data(withJSONObject: ["title": title, "language": language,
            "size_bytes": package.bytes, "sha256": package.sha256])
        return try await request("v1/book-alignments", method: "POST", body: body, key: key)
    }
    func complete(_ id: String) async throws -> CloudAlignmentJob {
        try await request("v1/book-alignments/\(id)/complete", method: "POST")
    }
    func start(_ id: String) async throws -> CloudAlignmentJob {
        try await request("v1/book-alignments/\(id)/start", method: "POST")
    }
    func upload(_ id: String, file: URL) async throws -> CloudAlignmentJob {
        let info: Upload = try await request("v1/book-alignments/\(id)/upload", method: "POST")
        try validateS3(info.url)
        var request = URLRequest(url: info.url); request.httpMethod = "PUT"
        for (key, value) in info.headers { request.setValue(value, forHTTPHeaderField: key) }
        guard try await send(request, file) == 200 else { throw CloudAlignmentFiles.invalid("Upload failed. Try uploading again.") }
        return try await complete(id)
    }
    func download(_ id: String) async throws -> URL {
        #if DEBUG
        if CloudResultUIFixture.enabled { return try await CloudResultUIFixture.archive() }
        #endif
        return try await downloads.download(link(toResultOf: id)) { try await self.link(toResultOf: id) }
    }
    /// The backend counts the bytes of the book against the downloads of the day for every link.
    private func link(toResultOf id: String) async throws -> BookDownload {
        try await request("v1/book-alignments/\(id)/result")
    }
    private func validateS3(_ url: URL) throws {
        guard S3ArtifactURL.isAllowed(url) else { throw BookDownloadError.invalidAddress }
    }
}
