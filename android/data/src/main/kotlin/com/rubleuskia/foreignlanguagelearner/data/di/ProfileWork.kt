package com.rubleuskia.foreignlanguagelearner.data.di

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Starts work in the scope of a profile that runs to its end even while the profile closes: the close waits for it.
 * Null, and nothing runs, when the scope has already been cancelled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun CoroutineScope.launchToTheEnd(block: suspend () -> Unit): Job? {
    val accepted = CompletableDeferred<Boolean>()
    val job = launch(start = CoroutineStart.ATOMIC) {
        withContext(NonCancellable) { if (accepted.await()) block() }
    }
    // Asked after the job became a child of the scope: from here on a close cannot miss it.
    val active = job.isActive
    accepted.complete(active)
    return job.takeIf { active }
}

/**
 * Runs [block] for a caller outside the scope of the profile, such as a view model. The block is cancelled with its
 * caller, but the profile does not close before it has cleaned up after itself.
 */
suspend fun <T> CoroutineScope.keepingProfileOpen(block: suspend () -> T): T {
    val ended = CompletableDeferred<Unit>()
    launchToTheEnd { ended.await() } ?: throw ProfileClosedException()
    try {
        return block()
    } finally {
        ended.complete(Unit)
    }
}
