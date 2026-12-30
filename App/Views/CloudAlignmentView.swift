import SwiftUI
import UniformTypeIdentifiers
import ZIPFoundation

struct CloudAlignmentView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var model = CloudAlignmentModel.current
    @State private var choosingAudio = true
    @State private var picking = false
    @State private var confirmingReset = false
    /// Why files cannot be chosen now: own files are synchronized only with Premium.
    @State private var obstacle: LibraryLimit?
    @State private var managesStorage = false
    @State private var premium = PremiumModel.shared
    private let languages = ["en", "fr", "es", "de", "it", "pl"]
    private let gate = PersonalBookGate.live

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(AppLanguage.text("Choose the recording and the text of one book. We synchronize them, so the text follows the voice."))
                }
                Section {
                    fileRow(model.draft.audio.count > 1 ? AppLanguage.format("%d audio files", model.draft.audio.count) : model.draft.audio.first?.name,
                            empty: "Choose audio", symbol: "headphones") { choose(audio: true) }
                        .accessibilityIdentifier("alignment.audio")
                    fileRow(model.draft.textName, empty: "Choose text", symbol: "doc.text") { choose(audio: false) }
                        .accessibilityIdentifier("alignment.text")
                } footer: {
                    Text(filesNote)
                }.disabled(model.locked || model.working)
                Section {
                    TextField("Book title", text: $model.draft.title)
                        .accessibilityIdentifier("alignment.title")
                    Picker("Book language", selection: $model.draft.language) {
                        ForEach(languages, id: \.self) { Text(SourceLanguage.name(for: $0)).tag($0) }
                    }
                }.disabled(model.locked || model.working)
                Section {
                    if let job = model.draft.job, !["awaiting_upload", "uploaded"].contains(job.status) {
                        CloudAlignmentStatus(job: job, service: model.service)
                        if job.status == "failed", !job.isCatalogBook { Button(AppLanguage.text("Try again")) { Task { await model.retry() } }.disabled(model.working) }
                    } else if let book = model.catalogBook {
                        CatalogBookNotice(book: book, id: book.id)
                    } else {
                        Text(AppLanguage.text(CloudAlignmentService.uploadNotice))
                            .font(.footnote).foregroundStyle(.secondary)
                            .listRowBackground(Color.clear).listRowSeparator(.hidden)
                            .accessibilityIdentifier("alignment.notice")
                        Button(AppLanguage.text("Create synchronized book")) { Task { await model.submit() } }
                            .buttonStyle(.borderedProminent).controlSize(.large)
                            .disabled(!model.canSubmit || model.working)
                            .listRowBackground(Color.clear)
                            .accessibilityIdentifier("alignment.create")
                    }
                }
                if model.working { ProgressView(AppLanguage.text(model.activity)) }
                if model.storageFull {
                    // After a book is deleted there, "Create synchronized book" sends the same files again.
                    Section {
                        Text(CloudStorageProblem.full.interfaceText).foregroundStyle(.red).accessibilityIdentifier("alignment.storage-full")
                        Button(AppLanguage.text("Manage cloud storage")) { managesStorage = true }.accessibilityIdentifier("alignment.manage-storage")
                    }
                }
                if let error = model.statusError {
                    Section {
                        Text(error).foregroundStyle(.red).accessibilityIdentifier("alignment.status-error")
                        Button("Refresh status") { Task { await model.refresh() } }.disabled(model.working)
                    }
                }
                if !model.jobs.isEmpty {
                    Section(AppLanguage.text("Your synchronized books")) {
                        ForEach(model.jobs) { job in
                            NavigationLink {
                                CloudAlignmentJobView(initial: job, service: model.service)
                            } label: {
                                VStack(alignment: .leading) { Text(job.title); Text(job.statusLine).font(.caption).foregroundStyle(.secondary) }
                            }
                        }
                    }
                }
                Section {
                    Button(AppLanguage.text("Start another book")) { confirmingReset = true }.disabled(model.working)
                        .confirmationDialog(AppLanguage.text("Start another book?"), isPresented: $confirmingReset, titleVisibility: .visible) {
                            Button(AppLanguage.text("Start another book")) { model.reset() }
                        } message: { Text("This clears the local draft. Submitted requests stay in the list.") }
                } footer: { Text("You can close the app during processing. Reopen this screen to restore the latest status. Cloud files are kept until you delete them or your account.") }
            }
            .nativeForm()
            .errorBanner(model.error, identifier: "alignment.error")
            .navigationTitle(AppLanguage.text("Audio and text"))
            .libraryLimitSheet($model.limit)
            .sheet(isPresented: $managesStorage) { CloudStorageView() }
            .announcesError(model.storageFull ? CloudStorageProblem.full.interfaceText : nil)
            .task {
                obstacle = await gate.obstacle(.synchronization)
                // The status of a book already sent stays reachable after Premium has ended.
                if model.draft.job == nil { model.limit = obstacle }
            }
            // The Premium page has closed: Premium may have been bought on it.
            .onChange(of: model.limit) { _, shown in
                if shown == nil, obstacle != nil { Task { obstacle = await gate.obstacle(.synchronization) } }
            }
            #if DEBUG
            .task {
                // Stands in for the file picker, which UI tests cannot drive.
                if LaunchArguments.contains("--broken-text-fixture"), let url = try? SubtitleImportUIFixture.brokenText() { await model.selectText(url) }
                if CatalogRecognitionUIFixture.enabled, let url = try? SubtitleImportUIFixture.files().0 { await model.selectAudio([url]) }
            }
            #endif
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
            .fileImporter(isPresented: $picking, allowedContentTypes: choosingAudio
                ? [.audio] : [.plainText, UTType(filenameExtension: "epub") ?? .data], allowsMultipleSelection: choosingAudio) { result in
                    switch result {
                    case .success(let urls):
                        let audio = choosingAudio
                        Task {
                            if audio { await model.selectAudio(urls) }
                            else if let url = urls.first { await model.selectText(url) }
                        }
                    case .failure(let error): model.error = error.interfaceText
                    }
                }
            .onChange(of: model.draft.title) { model.saveFields() }
            .onChange(of: model.draft.language) { model.saveFields() }
            .task(id: scenePhase) {
                guard scenePhase == .active else { return }
                repeat {
                    if await gate.signedIn() { await model.refresh() }
                    do { try await Task.sleep(for: .seconds(5)) } catch { return }
                } while !Task.isCancelled
            }
        }
    }

    /// The hours are named only when the backend has given them.
    private var filesNote: String {
        let files = AppLanguage.text("Audio: MP3, M4A or WAV, one or several files in order of their names. Text: TXT or EPUB. The recording must match the text.")
        guard let hours = premium.limits?.alignmentHours else { return files }
        return files + " " + AppLanguage.format("Premium synchronizes up to %d hours of audio a month.", hours)
    }

    /// Opens the file picker, or the Premium page for an account without Premium.
    private func choose(audio: Bool) {
        if let obstacle { model.limit = obstacle } else { choosingAudio = audio; picking = true }
    }

    private func fileRow(_ chosen: String?, empty: String, symbol: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Label(chosen ?? AppLanguage.text(empty), systemImage: symbol)
                Spacer()
                if chosen != nil { Image(systemName: "checkmark.circle.fill").foregroundStyle(.tint) }
            }
        }
    }
}

private struct CloudAlignmentStatus: View {
    let job: CloudAlignmentJob
    let service: CloudAlignmentService
    @State private var result = CloudResultDownload()
    @ViewBuilder var body: some View {
        if job.isCatalogBook { CatalogBookNotice(book: nil, id: job.catalog_book_id) } else { progress }
    }
    private var progress: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(job.statusText).accessibilityIdentifier("alignment.status")
            ProgressView(value: Double(job.progress), total: 100)
                .accessibilityValue("\(job.progress)%")
            if let remaining = job.remainingText {
                Text(remaining).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("alignment.remaining")
            }
            if !job.terminal { Text("Progress follows processing stages; the alignment stage may take a while.").font(.footnote).foregroundStyle(.secondary) }
            if job.status == "succeeded_with_review" { Text("Listen to the result and review uncertain word timings.").font(.footnote) }
            if let code = job.error_code { Text(CloudAlignmentService.message(for: code)).foregroundStyle(.red) }
            if job.succeeded {
                Button("Download and import book") {
                    result.start { [service, id = job.id] in try await service.download(id) }
                }.buttonStyle(.borderedProminent).disabled(result.running)
                    .accessibilityIdentifier("alignment.import")
            }
            if result.running { ProgressView("Downloading book…") }
            if let error = result.error { Text(error).foregroundStyle(.red) }
        }
        .announcesError(result.error)
        .sheet(item: $result.archive) { BookImportView(suppliedArchive: $0.url, personalBookID: job.personal_book_id) }
    }
}

/// Own audio that is a prepared catalog book: it is read from the catalog, and nothing is synchronized.
private struct CatalogBookNotice: View {
    /// The book as the catalog answered before the upload; a job that failed on the server names only its id.
    let book: CatalogBook?
    let id: String?
    @State private var opening = false
    @State private var error: String?
    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(CloudAlignmentService.message(for: CloudAlignmentJob.catalogBookCode)).accessibilityIdentifier("alignment.catalogBook")
            if let id {
                Button(AppLanguage.text("Open it in the catalog")) {
                    opening = true
                    Task {
                        defer { opening = false }
                        do { try await CatalogModel.shared.open(id, known: book); error = nil }
                        catch { self.error = error.interfaceText }
                    }
                }.buttonStyle(.borderedProminent).disabled(opening)
                    .accessibilityIdentifier("alignment.openCatalogBook")
            }
            if let error { Text(error).foregroundStyle(.red) }
        }
        .announcesError(error)
    }
}

private struct CloudAlignmentJobView: View {
    let initial: CloudAlignmentJob
    let service: CloudAlignmentService
    @State private var latest: CloudAlignmentJob?
    @State private var error: String?
    @State private var starting = false
    @Environment(\.scenePhase) private var scenePhase
    var body: some View {
        Form {
            if (latest ?? initial).status == "uploaded" {
                Button(AppLanguage.text("Create synchronized book")) {
                    starting = true
                    Task {
                        defer { starting = false }
                        do { latest = try await service.start(initial.id); error = nil }
                        catch { self.error = error.interfaceText }
                    }
                }.disabled(starting)
            }
            Section { CloudAlignmentStatus(job: latest ?? initial, service: service) }
        }
        .errorBanner(error, identifier: "alignment.error")
        .navigationTitle(initial.title)
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            repeat {
                do { latest = try await service.status(initial.id); error = nil }
                catch is CancellationError { return }
                catch { self.error = error.interfaceText }
                do { try await Task.sleep(for: .seconds(5)) } catch { return }
            } while !Task.isCancelled && latest?.terminal != true
        }
    }
}

#if DEBUG
/// `--recognized-audio-fixture`: audio is chosen for a synchronization and the catalog answers that it is "Lalka" of
/// `--catalog-navigation-fixture`. The draft is kept apart from the real one, which other UI tests read.
enum CatalogRecognitionUIFixture {
    static var enabled: Bool { LaunchArguments.contains("--uitesting") && LaunchArguments.contains("--recognized-audio-fixture") }
    @MainActor static var book: CatalogBook { CatalogNavigationUIFixture.books[1] }
    static let drafts = FileManager.default.temporaryDirectory.appending(path: "RecognizedAudio-\(UUID().uuidString)", directoryHint: .isDirectory)
}

/// A finished book in "Your synchronized books", without an account or a server.
enum CloudResultUIFixture {
    static var enabled: Bool { LaunchArguments.contains("--cloud-result-fixture") }
    static let job = CloudAlignmentJob(job_id: "fixture", title: "Synchronized example", language: "pl", status: "succeeded", progress: 100, error_code: nil)

    /// `--slow-cloud-result-fixture`: the archive arrives after five seconds.
    static func archive() async throws -> URL {
        if LaunchArguments.contains("--slow-cloud-result-fixture") { try? await Task.sleep(for: .seconds(5)) }
        let url = FileManager.default.temporaryDirectory.appending(path: "cloud-result-example-\(UUID()).zip")
        try Archive(url: url, accessMode: .create).addEntry(with: "chapter.wav", fileURL: SubtitleImportUIFixture.files().0)
        return url
    }
}
#endif
