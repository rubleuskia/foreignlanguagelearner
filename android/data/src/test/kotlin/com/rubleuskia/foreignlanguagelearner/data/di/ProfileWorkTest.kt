package com.rubleuskia.foreignlanguagelearner.data.di

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What `ProfileScopeManager.close` waits for when it cancels the scope of the profile. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileWorkTest {
    private fun TestScope.profileScope() = CoroutineScope(coroutineContext + SupervisorJob())

    @Test
    fun aCloseWaitsForTheLastWorkOfAScreen() = runTest {
        val profile = profileScope()
        val slow = CompletableDeferred<Unit>()
        val done = mutableListOf<String>()
        profile.launchToTheEnd {
            slow.await()
            done += "saved"
        }
        // Not even started yet: the close comes first.
        val close = launch { profile.coroutineContext.job.cancelAndJoin() }
        runCurrent()
        assertFalse(close.isCompleted)

        slow.complete(Unit)
        close.join()
        assertEquals(listOf("saved"), done)
    }

    @Test
    fun nothingStartsAfterTheClose() = runTest {
        val profile = profileScope()
        profile.coroutineContext.job.cancelAndJoin()
        val done = mutableListOf<String>()

        assertNull(profile.launchToTheEnd { done += "saved" })
        val error = runCatching { profile.keepingProfileOpen { done += "imported" } }.exceptionOrNull()
        runCurrent()

        assertTrue("$error", error is ProfileClosedException)
        assertEquals(emptyList<String>(), done)
    }

    /** A cancelled import puts its files back; until then the files of the profile must not move. */
    @Test
    fun aCloseWaitsUntilACancelledImportHasCleanedUp() = runTest {
        val profile = profileScope()
        val slow = CompletableDeferred<Unit>()
        val import = launch {
            profile.keepingProfileOpen {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { slow.await() }
                }
            }
        }
        runCurrent()
        import.cancel()
        val close = launch { profile.coroutineContext.job.cancelAndJoin() }
        runCurrent()
        val waits = !close.isCompleted
        // Before the check: nothing else would let the import, and with it a failed test, end.
        slow.complete(Unit)
        close.join()
        assertTrue(waits)
        assertTrue(import.isCompleted)
    }
}
