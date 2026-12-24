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
                            empty: "Choose audio", symbol: "headphones") { choosingAudio = true; picking = true }
                        .accessibilityIdentifier("alignment.audio")
                    fileRow(model.draft.textName, empty: "Choose text", symbol: "doc.text") { choosingAudio = false; picking = true }
                        .accessibilityIdentifier("alignment.text")
                } footer: {
                    Text(AppLanguage.text("Audio: MP3, M4A or WAV, one or several files in order of their names. Text: TXT or EPUB. Up to 100 MB together. The recording must match the text."))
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
                        if job.status == "failed" { Button(AppLanguage.text("Try again")) { Task { await model.retry() } }.disabled(model.working) }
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
                } footer: { Text("You can close the app during processing. Reopen this screen to restore the latest status. Cloud artifacts are kept for 30 days.") }
            }
            .nativeForm()
            .errorBanner(model.error, identifier: "alignment.error")
            .navigationTitle(AppLanguage.text("Audio and text"))
            .libraryLimitSheet($model.limit)
            .task {
                // A book already sent holds its place, so its status stays reachable with every place used.
                if model.draft.job == nil { model.limit = await gate.obstacle() }
            }
            #if DEBUG
            .task {
                // Stands in for the file picker, which UI tests cannot drive.
                guard LaunchArguments.contains("--broken-text-fixture"), let url = try? SubtitleImportUIFixture.brokenText() else { return }
                await model.selectText(url)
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
    @State private var downloading = false
    @State private var error: String?
    private struct Result: Identifiable { let id = UUID(); let url: URL }
    @State private var result: Result?
    @State private var downloadedURL: URL?
    var body: some View {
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
                    downloading = true; error = nil
                    Task {
                        defer { downloading = false }
                        do {
                            let url = try await service.download(job.id)
                            downloadedURL = url; result = Result(url: url)
                        }
                        catch { self.error = error.interfaceText }
                    }
                }.buttonStyle(.borderedProminent).disabled(downloading)
                    .accessibilityIdentifier("alignment.import")
            }
            if downloading { ProgressView("Downloading book…") }
            if let error { Text(error).foregroundStyle(.red) }
        }
        .announcesError(error)
        .sheet(item: $result, onDismiss: {
            if let downloadedURL { try? FileManager.default.removeItem(at: downloadedURL) }
            downloadedURL = nil
        }) { BookImportView(suppliedArchive: $0.url, personalBookID: job.personal_book_id) }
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
/// A finished book in "Your synchronized books", without an account or a server.
enum CloudResultUIFixture {
    static var enabled: Bool { LaunchArguments.contains("--cloud-result-fixture") }
    static let job = CloudAlignmentJob(job_id: "fixture", title: "Synchronized example", language: "pl", status: "succeeded", progress: 100, error_code: nil)

    static func archive() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appending(path: "cloud-result-example-\(UUID()).zip")
        try Archive(url: url, accessMode: .create).addEntry(with: "chapter.wav", fileURL: SubtitleImportUIFixture.files().0)
        return url
    }
}
#endif
