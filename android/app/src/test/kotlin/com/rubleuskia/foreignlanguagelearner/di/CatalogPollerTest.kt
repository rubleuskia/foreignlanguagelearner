package com.rubleuskia.foreignlanguagelearner.di

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogPolling
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * `CatalogService.poll` on iOS runs from launch; here the poller follows the process lifecycle it is given, which the
 * main activity provides at launch, not the first catalog screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CatalogPollerTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }
    private val model = object : CatalogPolling {
        var polls = 0
        var suspensions = 0
        override suspend fun poll() {
            polls += 1
        }
        override fun suspendAutomaticDownloads() {
            suspensions += 1
        }
    }

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun pollsWhileTheProcessIsStartedAndSuspendsDownloadsWhenItStops() {
        CatalogPoller({ model }, owner.lifecycle)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        scope.runCurrent()
        assertEquals(0, model.polls)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        scope.runCurrent()
        assertEquals(1, model.polls)
        scope.advanceTimeBy(CatalogPoller.POLL_INTERVAL_MILLIS)
        scope.runCurrent()
        assertEquals(2, model.polls)

        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        scope.advanceTimeBy(CatalogPoller.POLL_INTERVAL_MILLIS * 2)
        scope.runCurrent()
        assertEquals(2, model.polls)
        assertEquals(1, model.suspensions)
    }

    @Test fun aLaterProfileIsPolledWithoutANewPoller() {
        var current: CatalogPolling? = null
        CatalogPoller({ current }, owner.lifecycle)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        scope.runCurrent()
        assertEquals(0, model.polls)
        current = model
        scope.advanceTimeBy(CatalogPoller.POLL_INTERVAL_MILLIS)
        scope.runCurrent()
        assertEquals(1, model.polls)
    }
}
