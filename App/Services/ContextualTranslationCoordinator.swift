import Foundation
import NaturalLanguage
import Observation
import SwiftData

enum WordSelectionExpander {
    static func expandedRange(in text: String, selection: NSRange, language: String? = nil) -> NSRange {
        let source = text as NSString
        guard selection.location != NSNotFound, selection.length > 0,
              NSMaxRange(selection) <= source.length,
              Range(selection, in: text) != nil else { return selection }

        let tokenizer = NLTokenizer(unit: .word)
        if let language, !language.isEmpty { tokenizer.setLanguage(NLLanguage(rawValue: SourceLanguage.canonical(language))) }
        tokenizer.string = text
        var expanded = selection
        tokenizer.enumerateTokens(in: text.startIndex..<text.endIndex) { range, _ in
            let token = NSRange(range, in: text)
            if NSIntersectionRange(token, selection).length > 0 {
                expanded = NSUnionRange(expanded, token)
            }
            return true
        }
        return expanded
    }
}

enum ContextualTranslationStatus: Equatable {
    case idle
    case translatingContext
    case failed(String)
}

@MainActor @Observable
final class ContextualTranslationCoordinator {
    private struct Request {
        let entryID: UUID
        let revision: Int
        /// Asked for by the app and not by the learner: a failure says nothing and leaves the earlier translation.
        let quiet: Bool
    }

    private(set) var status: ContextualTranslationStatus = .idle
    /// True when the last failure is one that signing in or enabling cloud analysis fixes, not a transient error.
    var needsSetup: Bool {
        guard case .failed = status else { return false }
        return failureCode?.needsSetup == true
    }
    /// True when the last failure is the used-up free requests.
    var needsPremium: Bool {
        guard case .failed = status else { return false }
        return failureCode?.needsPremium == true
    }
    private(set) var failureCode: ContextAnalysisError?
    private var request: Request?
    private var modelContext: ModelContext?
    private var contextTask: Task<Void, Never>?

    /// After a reset of the saved answers a phrase asks for its translation again when it is opened. Until the new one comes, and
    /// without a connection or requests, it shows the one it has.
    func refreshIfNeeded(_ entry: DictionaryEntry, context: ModelContext, service: any ContextAnalysisServing) {
        guard entry.needsFreshTranslation, status != .translatingContext, ContextAnalysisSettings.isCloudAnalysisEnabled() else { return }
        translateContext(for: entry, context: context, service: service, allowPhraseFallback: true, quiet: true)
    }

    /// `fresh` asks the model again although the answer is kept on the device; a precise answer is not replaced by a usual one.
    func translateContext(for entry: DictionaryEntry, context: ModelContext, service: any ContextAnalysisServing,
                          allowPhraseFallback: Bool = false, fresh: Bool = false, quiet: Bool = false) {
        let savedSentence = ContextSentenceExtractor.sentence(for: entry)
        guard let sentence = savedSentence ?? (allowPhraseFallback
            ? ContextSentence(text: entry.text, selection: NSRange(location: 0, length: (entry.text as NSString).length))
            : nil) else {
            failureCode = .invalidContext
            status = .failed("No surrounding sentence is available for this entry.")
            return
        }
        let contextText = savedSentence == nil ? entry.text : (entry.contextText ?? sentence.text)
        let location = savedSentence == nil ? 0 : (entry.contextSelectionLocation ?? 0)
        let length = savedSentence == nil ? (entry.text as NSString).length : (entry.contextSelectionLength ?? 0)
        contextTask?.cancel()
        modelContext = context
        entry.contextAnalysisRevision += 1
        try? context.save()
        let snapshot = Request(entryID: entry.id, revision: entry.contextAnalysisRevision, quiet: quiet)
        let analysisRequest: ContextAnalysisRequest
        do {
            analysisRequest = try ContextAnalysisRequestBuilder.build(.init(
                subject: .dictionaryEntry(entry.id), revision: snapshot.revision,
                expectedSelectedText: entry.text,
                context: SelectionContext(text: contextText,
                                          selection: NSRange(location: location, length: length)),
                sourceLanguage: entry.sourceLanguageCode,
                targetLanguage: entry.targetLanguageCode
            ))
        } catch let error as ContextAnalysisError {
            if !quiet { show(error) }
            return
        } catch {
            if !quiet { show(.unknown) }
            return
        }
        request = snapshot
        if let known = SelectionAnswer.find(SelectionAnswer.key(for: analysisRequest), in: context), !fresh || known.isPrecise {
            completeContext(snapshot, selected: known.translation, explanation: known.explanation)
            return
        }
        status = .translatingContext
        contextTask = Task { [weak self] in
            do {
                let result = try await service.analyze(analysisRequest)
                SelectionAnswer.keep(result.directTranslation, explanation: result.contextExplanation, for: analysisRequest, in: context)
                try Task.checkCancellation()
                self?.completeContext(snapshot, selected: result.directTranslation,
                                      explanation: result.contextExplanation)
            } catch is CancellationError {
                self?.cancel(snapshot)
            } catch let error as ContextAnalysisError {
                self?.fail(snapshot, error)
            } catch {
                self?.fail(snapshot, .unknown)
            }
        }
    }

    func clearError() {
        if case .failed = status { status = .idle }
    }

    func cancelCurrentRequest() {
        contextTask?.cancel()
        contextTask = nil
        request = nil
        status = .idle
    }

    private func completeContext(_ request: Request, selected: String, explanation: String) {
        guard let entry = currentEntry(for: request) else { return }
        let needsBreakdown = !ContextAnalysisWords.wordsToExplain(
            in: entry.text, language: entry.sourceLanguageCode
        ).isEmpty
        guard !selected.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !needsBreakdown || !explanation.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            fail(request, .invalidOutput)
            return
        }
        let previous = (entry.contextSelectedTranslationText, entry.contextTranslationText,
                        entry.contextAnalysisUpdatedAt)
        let replaced = (entry.translationText, entry.translationUpdatedAt)
        if entry.needsFreshTranslation, entry.translationOrigin == .openAI {
            entry.translationText = selected
            entry.translationUpdatedAt = .now
        }
        let wasStale = entry.needsFreshTranslation
        entry.needsFreshTranslation = false
        entry.contextSelectedTranslationText = selected
        entry.contextTranslationText = explanation
        entry.contextAnalysisUpdatedAt = .now
        do {
            try modelContext?.save()
            contextTask = nil
            status = .idle
            self.request = nil
        } catch {
            entry.contextSelectedTranslationText = previous.0
            entry.contextTranslationText = previous.1
            entry.contextAnalysisUpdatedAt = previous.2
            (entry.translationText, entry.translationUpdatedAt) = replaced
            entry.needsFreshTranslation = wasStale
            fail(request, .persistence)
            Task { await DiagnosticLog.shared.record(.init(event: "dictionary_save_failed", error: .persistence)) }
        }
    }

    private func show(_ error: ContextAnalysisError) {
        failureCode = error
        status = .failed(error.userMessage)
    }

    private func fail(_ request: Request, _ error: ContextAnalysisError) {
        guard self.request?.revision == request.revision else { return }
        contextTask = nil
        if request.quiet { status = .idle } else { show(error) }
        self.request = nil
    }

    private func cancel(_ request: Request) {
        guard self.request?.revision == request.revision else { return }
        contextTask = nil
        status = .idle
        self.request = nil
    }

    private func currentEntry(for request: Request) -> DictionaryEntry? {
        guard let context = modelContext else { return nil }
        let id = request.entryID
        var descriptor = FetchDescriptor<DictionaryEntry>(predicate: #Predicate { $0.id == id })
        descriptor.fetchLimit = 1
        guard let entry = try? context.fetch(descriptor).first,
              entry.contextAnalysisRevision == request.revision else { return nil }
        return entry
    }
}
