package com.rubleuskia.foreignlanguagelearner.ui.account

import android.app.Application
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.di.ProfileScopeManager
import com.rubleuskia.foreignlanguagelearner.di.PlaybackModule
import com.rubleuskia.foreignlanguagelearner.ui.importing.MemoryProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** R4-PAR-02: a screen or a player works on the database of a profile, on a real file, while the profile closes. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ProfileCloseTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val running = CountDownLatch(1)
    private val proceed = CountDownLatch(1)
    private val screen = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file by lazy { File(folder.root, "Profiles/a/default.db") }
    private lateinit var database: ProfileDatabase
    private lateinit var manager: ProfileScopeManager
    private var previousHandler: Thread.UncaughtExceptionHandler? = null
    private val book = LearningItemEntity(
        id = UUID.randomUUID(),
        title = "Book",
        mediaKind = "text",
        mediaFilename = "",
        transcriptFilename = "text.txt",
        duration = 0.0,
    )

    @Before
    fun setUp() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
        database = ProfileDatabase.open(ApplicationProvider.getApplicationContext(), file)
        manager = MemoryProfile(folder.root, database).open()
        runBlocking { database.learningItems().upsert(book) }
    }

    @After
    fun tearDown() {
        proceed.countDown()
        screen.cancel()
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
    }

    private fun stop() {
        running.countDown()
        proceed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    /** Closes the profile while the work in [stop] waits; true when the close waited for it. */
    private fun closeWaits(): Boolean {
        assertTrue(running.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        val closing = thread { manager.close() }
        closing.join(CLOSE_MILLIS)
        val waited = closing.isAlive
        proceed.countDown()
        closing.join()
        return waited
    }

    private fun storedOffset(): Int? {
        val reopened = ProfileDatabase.open(ApplicationProvider.getApplicationContext(), file)
        return runBlocking { reopened.learningItems().get(book.id) }?.readingCharacterOffset.also { reopened.close() }
    }

    @Test
    fun theQueryOfAClearedScreenEndsBeforeTheDatabaseCloses() {
        val query = screen.launch {
            database.withTransaction {
                stop()
                database.openHelper.writableDatabase.query(
                    "SELECT COUNT(*) FROM learning_items",
                ).use { it.moveToFirst() }
            }
        }
        assertTrue(running.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        screen.cancel()

        val waited = closeWaits()
        runBlocking { query.join() }

        assertEquals("a query reached the closed database", emptyList<Throwable>(), uncaught)
        assertTrue("the close waits for the running query", waited)
    }

    @Test
    fun theLastPlaceOfAReaderIsSavedBeforeTheProfileCloses() {
        val progress = PlaybackModule.readingProgressStore(manager)
        screen.launch { database.withTransaction { stop() } }
        assertTrue(running.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        // Behind another write of the same database, when the profile starts to close.
        screen.launch(start = CoroutineStart.UNDISPATCHED) { progress.saveReadingOffset(book.id, 42) }

        val waited = closeWaits()

        assertEquals(emptyList<Throwable>(), uncaught)
        assertEquals(42, storedOffset())
        assertTrue(waited)
    }

    /** The file would come back to life, and with it an account the learner deleted. */
    @Test
    fun aPlaceSavedAfterTheCloseDoesNotReopenTheDatabase() {
        val progress = PlaybackModule.readingProgressStore(manager)
        manager.close()
        assertTrue(folder.root.resolve("Profiles").deleteRecursively())

        runBlocking { progress.saveReadingOffset(book.id, 42) }

        assertFalse(file.exists())
        manager.open(AccountProfile.guest)
    }

    private companion object {
        const val TIMEOUT_SECONDS = 15L
        const val CLOSE_MILLIS = 500L
    }
}
