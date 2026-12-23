package com.rubleuskia.foreignlanguagelearner.network.translation

import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisRequest
import com.rubleuskia.foreignlanguagelearner.core.context.ContextualPhraseResult
import com.rubleuskia.foreignlanguagelearner.network.diagnostics.DiagnosticLog
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Where a context analysis is computed; the account backend in the app, a fake in tests. */
fun interface ContextAnalysisProvider {
    suspend fun analyze(request: ContextAnalysisRequest): ContextualPhraseResult
}

class AccountContextAnalysisProvider @Inject constructor(private val client: AccountTranslationClient) : ContextAnalysisProvider {
    override suspend fun analyze(request: ContextAnalysisRequest): ContextualPhraseResult = client.analyze(request)
}

/**
 * The reader's queue of cloud analyses (`ContextAnalysisService` on iOS): one request runs, one more waits, a third is
 * refused with `busy`. Cancelling the caller cancels its running request or drops it from the queue.
 */
@Singleton
class ContextAnalysisService @Inject constructor(
    private val provider: ContextAnalysisProvider,
    private val availability: CloudAnalysisAvailability,
    private val log: DiagnosticLog,
) {
    private class Job(
        val request: ContextAnalysisRequest,
        val continuation: CancellableContinuation<ContextualPhraseResult>,
    )

    private class ActiveJob(val job: Job, val task: kotlinx.coroutines.Job)

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var active: ActiveJob? = null
    private var pending: Job? = null

    /** Whether a request runs and another waits behind it, so the next one is refused as busy; for tests. */
    internal val isSaturated: Boolean get() = synchronized(lock) { active != null && pending != null }

    suspend fun analyze(request: ContextAnalysisRequest): ContextualPhraseResult {
        val result = runCatching { analyzeConfigured(request) }
        val error = result.exceptionOrNull()
        if (error != null && error !is CancellationException) {
            val code = (error as? ContextAnalysisException)?.error ?: ContextAnalysisError.UNKNOWN
            if (code != ContextAnalysisError.CANCELLED) {
                log.record(
                    DiagnosticLog.Entry(event = "context_analysis_failed", error = code, requestID = request.requestID),
                )
            }
        }
        return result.getOrThrow()
    }

    private suspend fun analyzeConfigured(request: ContextAnalysisRequest): ContextualPhraseResult {
        if (!availability.isEnabled()) throw ContextAnalysisException(ContextAnalysisError.MISSING_CONFIGURATION)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel(request.requestID) }
            enqueue(Job(request, continuation))
        }
    }

    private fun enqueue(job: Job) {
        synchronized(lock) {
            if (active == null) {
                start(job)
                return
            }
            if (pending != null) {
                job.continuation.resumeWithException(ContextAnalysisException(ContextAnalysisError.BUSY))
                return
            }
            pending = job
        }
    }

    /** Called under [lock]. */
    private fun start(job: Job) {
        val task = scope.launch {
            val result = runCatching { provider.analyze(job.request) }
            complete(job.request.requestID, result)
        }
        active = ActiveJob(job, task)
    }

    private fun complete(requestID: UUID, result: Result<ContextualPhraseResult>) {
        val current: ActiveJob
        val next: Job?
        synchronized(lock) {
            current = active?.takeIf { it.job.request.requestID == requestID } ?: return
            active = null
            next = pending
            pending = null
            if (next != null) start(next)
        }
        val continuation = current.job.continuation
        if (continuation.isActive) {
            result.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
        }
    }

    private fun cancel(requestID: UUID) {
        synchronized(lock) {
            val current = active
            if (current != null && current.job.request.requestID == requestID) {
                current.task.cancel()
                return
            }
            if (pending?.request?.requestID == requestID) pending = null
        }
    }
}
