import Foundation
import Observation
import SwiftData
import Translation

enum SelectionTranslationStatus: Equatable {
    case idle
    case preparing
    case translating
    case ready
    case failed(String)
}

@MainActor @Observable
final class SelectionTranslationCoordinator {
    init(preview: SelectionTranslationPreview) {
        self.preview = preview
        if let translation = preview.cachedTranslation {
            selectedTranslation = translation
            contextExplanation = ""
            sourceSentence = preview.selectedText
            status = .ready
        }
    }
    struct RequestSnapshot: Sendable {
        let token: UUID
        let previewID: UUID
        let request: ContextAnalysisRequest
    }

    enum PreciseStatus: Equatable { case idle, translating, failed(ContextAnalysisError) }

    let preview: SelectionTranslationPreview
    /// The answers this one belongs to; after a reset it is not shown again.
    let generation = AnswerCache.generation
    /// The translation shown is the one of the dearer model.
    private(set) var isPrecise = false
    /// The precise translation on its way; the usual one stays on the screen meanwhile and after a failure.
    private(set) var preciseStatus: PreciseStatus = .idle
    private(set) var status: SelectionTranslationStatus = .idle
    private(set) var selectedTranslation: String?
    private(set) var contextExplanation: String?
    private(set) var sourceSentence: String?
    private(set) var contextUnavailable = false
    private(set) var activeToken: UUID?
    private var request: RequestSnapshot?
    private var task: Task<Void, Never>?
    private var revision = 0
    /// Context of the saved entry; a late contextual result fills that entry in.
    private var saveContext: ModelContext?
    /// Where paid answers are kept (`SelectionAnswer`).
    private weak var answers: ModelContext?
    private weak var translator: DictionaryTranslationCoordinator?
    private(set) var savedEntryID: UUID?
    /// Why contextual translation failed, so the UI can offer the right fix.
    private(set) var failureCode: ContextAnalysisError?
    /// Persistence errors only. Translation failures are shown inline by `status`.
    var errorMessage: String?

    /// Saving never waits for translation. The phrase is stored at once with its
    /// source sentence; a contextual result (already available, in flight, or
    /// requested now) fills it in, and on-device translation is the fallback
    /// when contextual translation is not configured or fails.
    func saveToDictionary(context: ModelContext, service: any ContextAnalysisServing,
                          translator: DictionaryTranslationCoordinator? = nil) {
        // The entry may have been deleted in the dictionary since.
        if let id = savedEntryID, Self.entry(id, in: context) != nil { return }
        savedEntryID = nil
        answers = context
        errorMessage = nil
        let itemID = preview.sourceItemID
        let entry: DictionaryEntry
        do {
            let descriptor = FetchDescriptor<LearningItem>(predicate: #Predicate { $0.id == itemID })
            guard let item = try context.fetch(descriptor).first else {
                errorMessage = ContextAnalysisError.invalidContext.userMessage
                return
            }
            entry = DictionaryEntry(text: preview.selectedText, item: item,
                                    segmentIndex: preview.segmentIndex, context: preview.context,
                                    audioStart: preview.audioRange?.lowerBound,
                                    audioEnd: preview.audioRange?.upperBound,
                                    sourceTrackID: preview.sourceTrackID)
            entry.phraseAudioStart = preview.phraseAudioRange?.lowerBound
            entry.phraseAudioEnd = preview.phraseAudioRange?.upperBound
            entry.sourceLanguageCode = preview.sourceLanguageCode
            entry.targetLanguageCode = preview.targetLanguageCode
            if status == .ready { apply(to: entry) }
            context.insert(entry)
            do { try context.save() } catch { context.delete(entry); throw error }
        } catch {
            errorMessage = ContextAnalysisError.persistence.userMessage
            Task { await DiagnosticLog.shared.record(.init(event: "dictionary_save_failed", error: .persistence)) }
            return
        }
        fill(entry, context: context, service: service, translator: translator)
    }

    /// Gives a saved entry the translation of this phrase: the one the device has, or one that is requested now.
    func fill(_ entry: DictionaryEntry, context: ModelContext, service: any ContextAnalysisServing,
              translator: DictionaryTranslationCoordinator? = nil) {
        answers = context
        saveContext = context
        self.translator = translator
        savedEntryID = entry.id
        if status == .ready, !entry.hasTranslation { fillSavedEntry() }
        switch status {
        case .ready, .preparing, .translating: break
        case .failed: translateOnDevice()
        case .idle: begin(service: service)
        }
    }

    /// Remove the entry saved by this coordinator (toast "Undo").
    func undoSave() {
        guard let id = savedEntryID, let context = saveContext else { return }
        savedEntryID = nil
        saveContext = nil
        translator?.cancel(id)
        if let entry = Self.entry(id, in: context) {
            context.delete(entry)
            try? context.save()
        }
    }

    private func apply(to entry: DictionaryEntry) {
        guard let selectedTranslation, let contextExplanation else { return }
        entry.translationText = selectedTranslation
        entry.translationOrigin = .openAI
        entry.translationStatus = .ready
        entry.translationErrorCode = nil
        entry.translationUpdatedAt = .now
        entry.contextSelectedTranslationText = selectedTranslation
        entry.contextTranslationText = contextExplanation
        entry.contextAnalysisUpdatedAt = .now
        entry.needsFreshTranslation = false
    }

    /// Fill the already saved entry with the contextual result, unless the user
    /// meanwhile removed it or typed a translation of their own.
    private func fillSavedEntry() {
        guard let id = savedEntryID, let context = saveContext,
              let entry = Self.entry(id, in: context),
              entry.translationOrigin != .manual, entry.translationOrigin != .imported else { return }
        translator?.cancel(id)
        apply(to: entry)
        do { try context.save() } catch {
            errorMessage = ContextAnalysisError.persistence.userMessage
            Task { await DiagnosticLog.shared.record(.init(event: "dictionary_save_failed", error: .persistence)) }
        }
    }

    /// Queue on-device translation for a saved entry when it is available
    /// without a download; otherwise record why, as the Dictionary shows it.
    private func translateOnDevice() {
        guard let id = savedEntryID, let context = saveContext else { return }
        let translator = translator
        let source = preview.sourceLanguageCode, target = preview.targetLanguageCode
        Task { @MainActor [weak self] in
            let availability = await LanguageAvailability().status(from: Locale.Language(identifier: source),
                                                                     to: Locale.Language(identifier: target))
            guard self?.savedEntryID == id, let entry = Self.entry(id, in: context), !entry.hasTranslation else { return }
            if availability == .installed, let translator {
                translator.enqueue(entry, context: context)
            } else {
                entry.translationStatus = availability == .unsupported ? .unsupported : .needsDownload
                try? context.save()
            }
        }
    }

    private static func entry(_ id: UUID, in context: ModelContext) -> DictionaryEntry? {
        var descriptor = FetchDescriptor<DictionaryEntry>(predicate: #Predicate { $0.id == id })
        descriptor.fetchLimit = 1
        return try? context.fetch(descriptor).first
    }

    private func reportFailure(_ message: String, code: ContextAnalysisError = .invalidOutput) {
        status = .failed(message)
        failureCode = code
        Task { await DiagnosticLog.shared.record(.init(event: "selection_translation_failed", error: code)) }
        if savedEntryID != nil { translateOnDevice() }
    }


    func start(service: any ContextAnalysisServing, context: ModelContext? = nil) {
        guard request == nil, status == .idle else { return }
        if let context { answers = context }
        begin(service: service)
    }

    func retry(service: any ContextAnalysisServing) {
        invalidateRequest(resetStatus: true)
        failureCode = nil
        selectedTranslation = nil
        contextExplanation = nil
        begin(service: service)
    }

    /// Closing the sheet abandons an unsaved request. A request that will fill a
    /// saved entry keeps running, so the phrase still gets its translation.
    func dismiss() {
        errorMessage = nil
        guard savedEntryID == nil else { return }
        invalidateRequest(resetStatus: status != .ready)
    }

    func currentRequest() -> RequestSnapshot? { request }

    func acceptResult(token: UUID, previewID: UUID, result: ContextualPhraseResult) {
        guard request?.token == token, request?.previewID == previewID,
              preview.id == previewID else { return }
        let direct = result.directTranslation.trimmingCharacters(in: .whitespacesAndNewlines)
        let explanation = result.contextExplanation.trimmingCharacters(in: .whitespacesAndNewlines)
        let needsBreakdown = !ContextAnalysisWords.wordsToExplain(
            in: preview.selectedText, language: preview.sourceLanguageCode
        ).isEmpty
        guard !direct.isEmpty, !needsBreakdown || !explanation.isEmpty else {
            fail(token: token, previewID: previewID,
                 message: ContextAnalysisError.invalidOutput.userMessage)
            return
        }
        if let request, let answers { SelectionAnswer.keep(direct, explanation: explanation, for: request.request, in: answers) }
        show(translation: direct, explanation: explanation)
    }

    private func show(translation: String, explanation: String, precise: Bool = false) {
        isPrecise = precise
        selectedTranslation = translation
        contextExplanation = explanation
        status = .ready
        task = nil
        activeToken = nil
        request = nil
        failureCode = nil
        fillSavedEntry()
    }

    /// Asks the dearer model about the phrase that already has its usual translation. The answer is paid for with many requests,
    /// so the task holds this coordinator and finishes when the card is closed.
    func translatePrecisely(service: any ContextAnalysisServing, context: ModelContext) {
        guard status == .ready, !isPrecise, preciseStatus != .translating else { return }
        answers = context
        let request: ContextAnalysisRequest
        do { request = try makeRequest() } catch {
            preciseStatus = .failed(error as? ContextAnalysisError ?? .unknown)
            return
        }
        preciseStatus = .translating
        Task {
            do {
                let result = try await service.analyzePrecisely(request)
                let translation = result.directTranslation.trimmingCharacters(in: .whitespacesAndNewlines)
                let explanation = result.contextExplanation.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !translation.isEmpty else { throw ContextAnalysisError.invalidOutput }
                SelectionAnswer.keep(translation, explanation: explanation, precise: true, for: request, in: context)
                preciseStatus = .idle
                show(translation: translation, explanation: explanation, precise: true)
                fillEntryOfThisSentence(in: context)
            } catch is CancellationError {
                preciseStatus = .idle
            } catch {
                let code = error as? ContextAnalysisError ?? .unknown
                preciseStatus = code == .cancelled ? .idle : .failed(code)
            }
        }
    }

    /// A phrase saved earlier from the same place gets the precise translation too, unless the learner wrote their own.
    private func fillEntryOfThisSentence(in context: ModelContext) {
        guard savedEntryID == nil,
              let entry = DictionaryEntry.find(preview.selectedText, language: preview.sourceLanguageCode, in: context),
              entry.contextText == preview.context?.text, entry.contextSelectionLocation == preview.context?.selection.location,
              entry.translationOrigin != .manual, entry.translationOrigin != .imported else { return }
        apply(to: entry)
        do { try context.save() } catch { errorMessage = ContextAnalysisError.persistence.userMessage }
    }

    func fail(token: UUID, previewID: UUID, message: String, code: ContextAnalysisError = .invalidOutput) {
        guard request?.token == token, request?.previewID == previewID,
              preview.id == previewID else { return }
        task = nil
        activeToken = nil
        request = nil
        reportFailure(message, code: code)
    }

    private func begin(service: any ContextAnalysisServing) {
        failureCode = nil
        guard let context = preview.context else {
            contextUnavailable = true
            reportFailure(ContextAnalysisError.invalidContext.userMessage, code: .invalidContext)
            return
        }
        let sentence = ContextSentenceExtractor.sentence(text: context.text,
                                                         selection: context.selection)
        sourceSentence = sentence?.text
        contextUnavailable = false
        let analysisRequest: ContextAnalysisRequest
        do {
            analysisRequest = try makeRequest()
        } catch let error as ContextAnalysisError {
            reportFailure(error.userMessage, code: error)
            return
        } catch {
            reportFailure(ContextAnalysisError.unknown.userMessage, code: .unknown)
            return
        }
        if let answers, let known = SelectionAnswer.find(SelectionAnswer.key(for: analysisRequest), in: answers) {
            show(translation: known.translation, explanation: known.explanation, precise: known.isPrecise)
            return
        }
        let snapshot = RequestSnapshot(token: analysisRequest.requestID,
                                       previewID: preview.id, request: analysisRequest)
        activeToken = snapshot.token
        request = snapshot
        status = .translating
        task = Task { [weak self] in
            do {
                let result = try await service.analyze(analysisRequest)
                try Task.checkCancellation()
                self?.acceptResult(token: snapshot.token, previewID: snapshot.previewID,
                                   result: result)
            } catch is CancellationError {
                self?.cancel(token: snapshot.token, previewID: snapshot.previewID)
            } catch ContextAnalysisError.cancelled {
                self?.cancel(token: snapshot.token, previewID: snapshot.previewID)
            } catch let error as ContextAnalysisError {
                self?.fail(token: snapshot.token, previewID: snapshot.previewID,
                           message: error.userMessage, code: error)
            } catch {
                self?.fail(token: snapshot.token, previewID: snapshot.previewID,
                           message: ContextAnalysisError.unknown.userMessage, code: .unknown)
            }
        }
    }

    private func makeRequest() throws -> ContextAnalysisRequest {
        revision += 1
        return try ContextAnalysisRequestBuilder.build(.init(
            subject: .preview(preview.id), revision: revision,
            expectedSelectedText: preview.selectedText, context: preview.context,
            sourceLanguage: preview.sourceLanguageCode,
            targetLanguage: preview.targetLanguageCode
        ))
    }

    private func cancel(token: UUID, previewID: UUID) {
        guard request?.token == token, request?.previewID == previewID else { return }
        task = nil
        activeToken = nil
        request = nil
        status = .idle
        if savedEntryID != nil { translateOnDevice() }
    }

    private func invalidateRequest(resetStatus: Bool) {
        task?.cancel()
        task = nil
        activeToken = nil
        request = nil
        if resetStatus { status = .idle }
    }
}

/// Retain the last selection in this reader, including context and audio identity.
/// Reopening its popup reuses a successful result; another selection never inherits it.
@MainActor
final class SelectionTranslationCache {
    private var last: SelectionTranslationCoordinator?

    func coordinator(for preview: SelectionTranslationPreview) -> SelectionTranslationCoordinator {
        if let last {
            let previous = last.preview
            if last.generation == AnswerCache.generation, previous.selectedText == preview.selectedText,
               previous.cachedTranslation == preview.cachedTranslation,
               previous.context == preview.context,
               previous.sourceItemID == preview.sourceItemID,
               previous.sourceLanguageCode == preview.sourceLanguageCode,
               previous.targetLanguageCode == preview.targetLanguageCode,
               previous.sourceTrackID == preview.sourceTrackID,
               previous.audioRange == preview.audioRange,
               previous.segmentIndex == preview.segmentIndex {
                return last
            }
            last.dismiss()
        }
        let coordinator = SelectionTranslationCoordinator(preview: preview)
        last = coordinator
        return coordinator
    }
}
