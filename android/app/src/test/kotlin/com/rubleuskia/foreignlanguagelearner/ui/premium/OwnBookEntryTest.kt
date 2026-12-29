package com.rubleuskia.foreignlanguagelearner.ui.premium

import com.rubleuskia.foreignlanguagelearner.catalog.BuiltinDownloads
import com.rubleuskia.foreignlanguagelearner.catalog.CatalogModel
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentImporter
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentModel
import com.rubleuskia.foreignlanguagelearner.cloud.CloudAlignmentRemote
import com.rubleuskia.foreignlanguagelearner.data.repository.LibraryRepository
import com.rubleuskia.foreignlanguagelearner.di.CatalogEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.CatalogServices
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.premium.FakePremiumBackend
import com.rubleuskia.foreignlanguagelearner.premium.PersonalBookGate
import com.rubleuskia.foreignlanguagelearner.ui.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy

/** "Add your own book", "Audio and text" and the files of a book lead to Premium at once when it is known to be missing. */
@OptIn(ExperimentalCoroutinesApi::class)
class OwnBookEntryTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backend = FakePremiumBackend()

    /** Opening a page asks the service for nothing. */
    private val remote = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(CloudAlignmentRemote::class.java),
    ) { _, method, _ -> error("${method.name} was asked") } as CloudAlignmentRemote
    private val model by lazy { CloudAlignmentModel(remote, folder.root, scope) }
    private val services = object : CatalogServices {
        override val entry = object : CatalogEntryPoint {
            override fun catalog(): CatalogModel = error("unused")
            override fun builtinDownloads(): BuiltinDownloads = error("unused")
            override fun cloudAlignment() = model
            override fun cloudImporter(): CloudAlignmentImporter = error("unused")
            override fun libraryRepository(): LibraryRepository = error("unused")
        }
    }
    private val update = Route.ImportWizard(itemID = "book", action = "text")
    private val pages = listOf(
        Route.ImportWizard() to LibraryLimit.PERSONAL_BOOKS,
        update to LibraryLimit.PERSONAL_BOOKS,
        Route.CloudAlignment to LibraryLimit.PREMIUM_REQUIRED,
    )

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    /** What stands in front of [route]; null when the page opened. */
    private fun open(route: Any): StoppedEntry? {
        val entry = OwnBookEntryViewModel(services, PersonalBookGate(backend, backend))
        var opened = false
        entry.open(route) { opened = true }
        assertEquals(opened, entry.stopped.value == null)
        return entry.stopped.value.also {
            entry.dismiss()
            assertNull(entry.stopped.value)
        }
    }

    @Test
    fun aGuestAndAnAccountWithoutPremiumSeeThePremiumPage() {
        backend.known = false
        for ((route, limit) in pages) assertEquals(StoppedEntry(route, limit), open(route))
        backend.known = null
        backend.signedIn = false
        for ((route, limit) in pages) assertEquals(StoppedEntry(route, limit), open(route))
        assertEquals("nobody is asked", 0, backend.asked)
    }

    @Test
    fun withPremiumOrWithoutAnAnswerYetThePageOpens() {
        for (known in listOf(true, null)) {
            backend.known = known
            for ((route, _) in pages) assertNull(open(route))
        }
    }

    @Test
    fun aRequestAlreadySentStaysReachable() {
        File(folder.root, "draft.json").writeText(
            """{"title":"Book","language":"pl","key":"k",""" +
                """"job":{"job_id":"job-9","title":"Book","language":"pl","status":"aligning","progress":10}}""",
        )
        backend.known = false
        assertNull(open(Route.CloudAlignment))
        assertEquals(LibraryLimit.PERSONAL_BOOKS, open(Route.ImportWizard())?.limit)
    }
}
