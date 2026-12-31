import SwiftUI

protocol ContextAnalysisServing: Sendable {
    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult
    /// The same request answered by the dearer model.
    func analyzePrecisely(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult
    /// The sentences of one page translated by one request: one translation for each sentence, in the same order.
    func translatePage(_ request: PageTranslationRequest) async throws -> [String]
}

extension ContextAnalysisServing {
    /// For the stand-ins of tests and fixtures, which know one answer.
    func analyzePrecisely(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult { try await analyze(request) }

    /// For the stand-ins of tests and fixtures, which answer sentence by sentence: a page is its sentences one after another. The
    /// service of the app sends one request (`ContextAnalysisService.translatePage`).
    func translatePage(_ request: PageTranslationRequest) async throws -> [String] {
        var translations: [String] = []
        for sentence in request.sentences {
            var single = try ContextAnalysisRequestBuilder.build(.init(
                subject: .preview(UUID()), revision: 1, expectedSelectedText: sentence,
                context: .init(text: sentence, selection: NSRange(location: 0, length: sentence.utf16.count)),
                sourceLanguage: request.sourceLanguage, targetLanguage: request.targetLanguage, translationOnly: true))
            single.translationOnly = true
            translations.append(try await analyze(single).directTranslation.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        return translations
    }
}

actor ContextAnalysisService: ContextAnalysisServing {
    private struct Job {
        let request: ContextAnalysisRequest
        let provider: any ContextAnalysisProvider
        let continuation: CheckedContinuation<ContextualPhraseResult, Error>
    }

    private struct ActiveJob {
        let job: Job
        let task: Task<Void, Never>
    }

    private var active: ActiveJob?
    private var pending: Job?

    func analyze(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        do {
            return try await analyzeConfigured(request)
        } catch {
            let code = (error as? ContextAnalysisError) ?? .unknown
            if code != .cancelled, !(error is CancellationError) {
                await DiagnosticLog.shared.record(.init(event: "context_analysis_failed", error: code,
                                                        requestID: request.requestID))
            }
            throw error
        }
    }

    /// Asked for by a button of its own, so it does not wait in the queue of the usual requests.
    nonisolated func analyzePrecisely(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        do {
            try await ContextAnalysisSettings.requireCloudAnalysis()
            return try await AccountTranslationClient.shared.analyze(request, precise: true)
        } catch {
            let code = (error as? ContextAnalysisError) ?? .unknown
            if code != .cancelled, !(error is CancellationError) {
                await DiagnosticLog.shared.record(.init(event: "precise_translation_failed", error: code, requestID: request.requestID))
            }
            throw error
        }
    }

    /// A page does not wait in the queue of the single requests: the reader sends one page at a time, and a tap on a sentence
    /// meanwhile is answered beside it.
    nonisolated func translatePage(_ request: PageTranslationRequest) async throws -> [String] {
        do {
            try await ContextAnalysisSettings.requireCloudAnalysis()
            return try await AccountTranslationClient.shared.translatePage(request)
        } catch {
            let code = (error as? ContextAnalysisError) ?? .unknown
            if code != .cancelled, !(error is CancellationError) {
                await DiagnosticLog.shared.record(.init(event: "page_translation_failed", error: code))
            }
            throw error
        }
    }

    private func analyzeConfigured(_ request: ContextAnalysisRequest) async throws -> ContextualPhraseResult {
        try await ContextAnalysisSettings.requireCloudAnalysis()
        let provider: any ContextAnalysisProvider = AccountContextAnalysisProvider()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                enqueue(Job(request: request, provider: provider, continuation: continuation))
            }
        } onCancel: {
            Task { await self.cancel(requestID: request.requestID) }
        }
    }

    private func enqueue(_ job: Job) {
        guard active != nil else {
            start(job)
            return
        }
        guard pending == nil else {
            job.continuation.resume(throwing: ContextAnalysisError.busy)
            return
        }
        pending = job
    }

    private func start(_ job: Job) {
        let provider = job.provider
        let task = Task {
            let result: Result<ContextualPhraseResult, Error>
            do {
                result = .success(try await provider.analyze(job.request))
            } catch {
                result = .failure(error)
            }
            complete(requestID: job.request.requestID, result: result)
        }
        active = ActiveJob(job: job, task: task)
    }

    private func complete(requestID: UUID, result: Result<ContextualPhraseResult, Error>) {
        guard let current = active, current.job.request.requestID == requestID else { return }
        active = nil
        current.job.continuation.resume(with: result)
        if let next = pending {
            pending = nil
            start(next)
        }
    }

    private func cancel(requestID: UUID) {
        if let current = active, current.job.request.requestID == requestID {
            current.task.cancel()
            return
        }
        if let next = pending, next.request.requestID == requestID {
            pending = nil
            next.continuation.resume(throwing: ContextAnalysisError.cancelled)
        }
    }
}

private struct ContextAnalysisServiceEnvironmentKey: EnvironmentKey {
    static let defaultValue: any ContextAnalysisServing = ContextAnalysisService()
}

extension EnvironmentValues {
    var contextAnalysisService: any ContextAnalysisServing {
        get { self[ContextAnalysisServiceEnvironmentKey.self] }
        set { self[ContextAnalysisServiceEnvironmentKey.self] = newValue }
    }
}
