import Foundation
import Observation

@MainActor @Observable final class CloudAlignmentModel {
    private static var opened: (profile: String, model: CloudAlignmentModel)?
    /// The unfinished book of the active account; another account never sees it.
    static var current: CloudAlignmentModel {
        let profile = ProfileStorage.currentID
        if let opened, opened.profile == profile { return opened.model }
        var directory = CloudAlignmentFiles.drafts(profile: profile)
        #if DEBUG
        if CatalogRecognitionUIFixture.enabled { directory = CatalogRecognitionUIFixture.drafts }
        #endif
        let model = CloudAlignmentModel(directory: directory)
        opened = (profile, model)
        return model
    }
    /// Files are on their way to the synchronization. The account must not change during it.
    static var isWorking: Bool { opened?.model.working ?? false }
    /// Audio files per book, the service's limit.
    static let maximumTracks = 500
    /// `sha256` is of the file as it was chosen.
    struct Track: Codable, Equatable { let file: String; let name: String; let sha256: String }
    /// What the catalog answered about the audio files with these SHA-256: the prepared book they are, or none.
    struct Recognition: Codable { let audio: Set<String>; let book: CatalogBook? }
    struct Draft: Codable {
        var title = ""
        var language = "pl"
        /// Staged copies in playback order.
        var audio: [Track] = []
        /// The answer about `audio`; `nil` until the catalog has answered.
        var recognition: Recognition?
        var text: String?
        var textName: String?
        var key = UUID().uuidString.lowercased()
        var packageBytes: Int?
        var packageSHA256: String?
        var job: CloudAlignmentJob?
    }
    var draft = Draft()
    var working = false
    var activity = ""
    var error: String?
    var statusError: String?
    /// Set when the account has no Premium or no hours left; the view shows the limits screen.
    var limit: LibraryLimit?
    /// The upload does not fit the person's cloud storage; the view offers the list of the books kept there.
    private(set) var storageFull = false
    /// A book was sent and its status may still be asked for.
    var hasRequests: Bool { draft.job != nil || !jobs.isEmpty }
    var jobs: [CloudAlignmentJob] = []
    let service: CloudAlignmentService
    private let directory: URL
    private var stateFile: URL { directory.appending(path: "draft.json") }
    var locked: Bool { draft.packageSHA256 != nil || draft.job != nil }
    /// The chosen audio is this prepared catalog book: it is read from the catalog, and nothing is uploaded.
    var catalogBook: CatalogBook? { draft.recognition?.book }
    var canSubmit: Bool { catalogBook == nil && !draft.audio.isEmpty && draft.text != nil && (1...200).contains(draft.title.trimmingCharacters(in: .whitespacesAndNewlines).count) }

    init(service: CloudAlignmentService = CloudAlignmentService(), directory: URL = CloudAlignmentFiles.root) {
        self.service = service; self.directory = directory
        if FileManager.default.fileExists(atPath: stateFile.path) {
            do { draft = try JSONDecoder().decode(Draft.self, from: Data(contentsOf: stateFile)) }
            catch { self.error = error.interfaceText }
        }
    }
    func save() throws {
        try CloudAlignmentFiles.initialize(directory)
        try JSONEncoder().encode(draft).write(to: stateFile, options: .atomic)
    }
    func saveFields() { do { try save() } catch { self.error = error.interfaceText } }
    /// Replaces the audio with these files, ordered by name (1, 2, 10), and asks the catalog whether it has this book.
    func selectAudio(_ urls: [URL]) async {
        await stage {
            guard urls.count <= Self.maximumTracks else { throw CloudAlignmentFiles.invalid("Choose at most 500 audio files.") }
            let ordered = urls.sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }
            let directory = self.directory
            let staged = try await Task.detached {
                var tracks: [Track] = []
                do {
                    for url in ordered {
                        let copy = try CloudAlignmentFiles.stage(url, audio: true, directory: directory)
                        tracks.append(Track(file: copy.name, name: url.lastPathComponent, sha256: copy.sha256))
                    }
                    return tracks
                } catch {
                    for track in tracks { try? FileManager.default.removeItem(at: directory.appending(path: track.file)) }
                    throw error
                }
            }.value
            let hashes = staged.map(\.sha256)
            var recognition = self.draft.recognition
            // The same files are not asked about twice.
            if recognition?.audio != Set(hashes) {
                // An unanswered question does not stop the learner: the server checks the uploaded files again.
                do { recognition = Recognition(audio: Set(hashes), book: try await self.service.recognizeCatalogBook(audio: hashes)) }
                catch { recognition = nil }
            }
            let previous = self.draft.audio
            self.draft.audio = staged; self.draft.recognition = recognition
            return previous.map(\.file)
        }
    }
    func selectText(_ url: URL) async {
        await stage {
            let directory = self.directory
            let name = try await Task.detached { try CloudAlignmentFiles.stage(url, audio: false, directory: directory).name }.value
            let previous = self.draft.text
            // A title taken from the previous file follows the new one; a typed title stays.
            var title = SuggestedTitle(text: self.draft.title, suggestion: self.draft.textName.map(Self.title(ofFile:)) ?? "")
            title.suggest(Self.title(ofFile: url.lastPathComponent))
            self.draft.title = title.text
            self.draft.text = name; self.draft.textName = url.lastPathComponent
            return [previous].compactMap { $0 }
        }
    }
    private static func title(ofFile name: String) -> String { URL(filePath: name).deletingPathExtension().lastPathComponent }
    /// Runs a file selection that returns the staged copies it replaced.
    private func stage(_ select: () async throws -> [String]) async {
        guard !working, !locked else { return }
        working = true; activity = "Checking selected file…"; error = nil
        defer { working = false }
        do {
            let replaced = try await select()
            try save()
            for name in replaced { try? FileManager.default.removeItem(at: directory.appending(path: name)) }
        } catch { self.error = error.interfaceText }
    }
    /// Packs, uploads and starts the book. Every step is saved, so pressing the button again continues where it stopped.
    func submit() async {
        guard !working, canSubmit, let text = draft.text else { return }
        working = true; activity = "Preparing files…"; error = nil; storageFull = false
        defer { working = false }
        do {
            try await service.forOneAccount { try await self.send(text: text) }
        } catch let limit as LibraryLimit { self.limit = limit }
        catch CloudStorageProblem.full { storageFull = true }
        catch { self.error = error.interfaceText }
    }
    /// A book was deleted from the cloud ("Books in the cloud"): there is room again, so the files that did not fit can be sent.
    /// When it was the request of this draft, the chosen files stay on the device and can be sent again as a new request.
    func leftCloud(_ id: String) {
        storageFull = false
        jobs.removeAll { $0.id == id }
        guard draft.job?.id == id, !working else { return }
        draft.job = nil; draft.key = UUID().uuidString.lowercased()
        saveFields()
    }
    private func send(text: String) async throws {
        let package: CloudAlignmentFiles.Package
        if let bytes = draft.packageBytes, let sha = draft.packageSHA256 {
            package = .init(bytes: bytes, sha256: sha)
        } else {
            let directory = directory, audio = draft.audio.map(\.file)
            package = try await Task.detached { try CloudAlignmentFiles.package(audio: audio, text: text, directory: directory) }.value
            draft.packageBytes = package.bytes; draft.packageSHA256 = package.sha256
            try save() // Freeze the exact payload before any potentially ambiguous network outcome.
        }
        activity = "Uploading files…"
        if draft.job == nil {
            draft.job = try await service.create(title: draft.title, language: draft.language, package: package, key: draft.key)
            try save()
        }
        guard let job = draft.job else { return }
        var current = try await service.status(job.id)
        if current.status == "awaiting_upload" {
            current = try await service.upload(current.id, file: directory.appending(path: "input.zip"))
        }
        draft.job = current; try save()
        if current.status == "uploaded" {
            activity = "Adding book to queue…"
            draft.job = try await service.start(current.id); try save()
        }
    }
    /// Sends the same files again as a new request after a failure.
    func retry() async {
        guard !working, let job = draft.job, job.status == "failed", !job.isCatalogBook else { return }
        draft.job = nil; draft.key = UUID().uuidString.lowercased()
        await submit()
    }
    func refresh() async {
        guard !working else { return }
        do {
            try await service.forOneAccount { try await self.load() }
            statusError = nil
        } catch is CancellationError { }
        catch { self.statusError = error.interfaceText }
    }
    private func load() async throws {
        if let job = draft.job {
            var latest = try await service.status(job.id)
            if latest.status == "awaiting_upload" {
                // Recover a PUT that finished just before the app was closed.
                if let completed = try? await service.complete(job.id) { latest = completed }
            }
            guard !working, draft.job?.id == job.id else { return }
            draft.job = latest; try save()
        }
        jobs = try await service.jobs()
    }
    func reset() {
        guard !working else { return }
        do {
            let previous = draft
            draft = Draft(); try save()
            for name in previous.audio.map(\.file) + [previous.text, "input.zip"].compactMap({ $0 }) {
                try? FileManager.default.removeItem(at: directory.appending(path: name))
            }
            error = nil
        } catch { self.error = error.interfaceText }
    }
}
