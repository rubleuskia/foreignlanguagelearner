package com.rubleuskia.foreignlanguagelearner.ui.account

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.library.LibraryStartup
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A switch of the account closes the profile while the library startup still reads its database. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HiltProfileScopesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val queryRunning = CountDownLatch(1)
    private val finishQuery = CountDownLatch(1)
    private lateinit var profile: MemoryProfile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Before
    fun setUp() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
    }

    @After
    fun tearDown() {
        finishQuery.countDown()
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
    }

    /** The query the startup follows the library with stops right before it reaches SQLite, until [finishQuery]. */
    private fun databaseWithASlowLibraryQuery(): ProfileDatabase = Room
        .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ProfileDatabase::class.java)
        .setQueryCallback(
            { sql, _ ->
                if ("FROM learning_items" in sql && profile.vocabulary().ready) {
                    queryRunning.countDown()
                    finishQuery.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                }
            },
            Runnable::run,
        )
        .build()

    @Test
    fun theDatabaseClosesOnlyAfterTheQueryOfTheStartupEnded() {
        profile = MemoryProfile(folder.root, databaseWithASlowLibraryQuery())
        val manager = profile.open()
        val startup = LibraryStartup(manager)
        val scopes = HiltProfileScopes(manager, startup)
        startup.start()
        assertTrue("the startup reads the library", queryRunning.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))

        val closing = thread { scopes.close() }
        closing.join(CLOSE_MILLIS)
        val waited = closing.isAlive
        finishQuery.countDown()
        closing.join()

        assertTrue("the close waits for the running query", waited)
        assertEquals("a query reached the closed database", emptyList<Throwable>(), uncaught)
    }

    private companion object {
        const val TIMEOUT_SECONDS = 15L
        const val CLOSE_MILLIS = 500L
    }
}
