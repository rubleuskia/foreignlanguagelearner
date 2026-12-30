package com.rubleuskia.foreignlanguagelearner.network.cloud

import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.core.premium.CatalogBookAccess
import com.rubleuskia.foreignlanguagelearner.core.premium.ModelRequests
import com.rubleuskia.foreignlanguagelearner.core.premium.PlanLimits
import com.rubleuskia.foreignlanguagelearner.core.premium.PremiumSnapshot
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.LibraryBook
import com.rubleuskia.foreignlanguagelearner.network.account.AccountCredentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionError
import com.rubleuskia.foreignlanguagelearner.network.account.AccountSessionException
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.json
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.tokens
import com.rubleuskia.foreignlanguagelearner.network.account.MemoryAccountCredentialStore
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class CloudAlignmentClientTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val http = HttpExchange.client(25)
    private val client: CloudAlignmentClient by lazy {
        val credentials = AccountCredentials(
            "client",
            server.url(
                "/",
            ).toString(),
            SignInProvider.GOOGLE, "s", null, null, true, "access", "refresh", System.currentTimeMillis() + 900_000,
        )
        val session = AccountTestSupport.session(server, MemoryAccountCredentialStore(credentials), http)
        val downloads =
            BookDownloadService(BookDownloadService.defaultClient(), folder.root) { it.host == server.hostName }
        CloudAlignmentClient(session, server.url("/"), http, downloads) { it.host == server.hostName }
    }

    @After fun shutdown() = server.shutdown()

    private fun book(id: String, extra: String = ""): String =
        """{"id":"$id","title":"$id","language":"pl","author":"Author","genres":[],"shelves":["novels"],"duration":"1:00",""" +
            """"chapterCount":1,"sourceURL":"https://wolnelektury.pl/katalog/lektura/$id/","sourceVersion":"v1"$extra}"""

    private fun job(id: String, status: String): String =
        """{"job_id":"$id","title":"Book","language":"pl","status":"$status","progress":35,"error_code":null}"""

    @Test fun catalogFollowsTheCursorUntilTheServerReturnsNone() = runTest {
        server.enqueue(json("""{"books":[${book("first")}],"cursor":"next"}"""))
        server.enqueue(json("""{"books":[${book("second")}],"cursor":null}"""))
        val shown = ArrayList<List<String>>()
        val books = client.catalog { shown += it.map { book -> book.id } }
        assertEquals(listOf("first", "second"), books.map { it.id })
        assertEquals(listOf(listOf("first"), listOf("first", "second")), shown)
        val first = server.takeRequest()
        val second = server.takeRequest()
        assertEquals(listOf("/v1/catalog/books", "/v1/catalog/books?cursor=next"), listOf(first.path, second.path))
        assertEquals("Bearer access", first.getHeader("Authorization"))
    }

    @Test fun repeatedCursorIsRefusedInsteadOfLoopingForever() = runTest {
        server.enqueue(json("""{"books":[${book("first")}],"cursor":"next"}"""))
        server.enqueue(json("""{"books":[${book("second")}],"cursor":"next"}"""))
        val error = runCatching { client.catalog() }.exceptionOrNull()
        assertEquals("Invalid catalog cursor.", (error as CloudAlignmentException).message)
        assertEquals(2, server.requestCount)
    }

    /** The open catalog has the free books under other ids: one book is shown once, free, with the cover and the length. */
    @Test fun aFreeBookIsListedOnceWithTheCoverOfItsTwin() {
        fun listed(id: String, page: String) = CatalogBook(
            id = id,
            title = id,
            language = "pl",
            author = "A",
            genres = listOf("Nowela"),
            shelves = listOf("short-stories"),
            coverURL = "https://wolnelektury.pl/media/book/cover/$page.jpg",
            duration = "26:55",
            chapterCount = 1,
            sourceURL = "https://wolnelektury.pl/katalog/lektura/$page/",
            sourceVersion = "1",
        )
        val free = LibraryBook("katarynka", "Katarynka", "pl", bytes = 1, sha256 = "s")
        val books = CatalogBook.merged(
            listOf(free),
            listOf(listed("wl-katarynka", "katarynka"), listed("wl-antek", "antek")),
        )
        assertEquals(listOf("katarynka", "wl-antek"), books.map { it.id })
        val first = books.first()
        assertEquals("https://wolnelektury.pl/media/book/cover/katarynka.jpg", first.coverURL)
        assertEquals("26:55", first.duration)
        assertEquals(listOf("Nowela"), first.genres)
        assertEquals(listOf("ready", "short-stories"), first.shelves)
        assertEquals(free, first.prepared)
        // Without the open catalog the free books are still there, with the cover the library names for them.
        assertEquals(
            listOf("" to "https://wolnelektury.pl/media/book/cover/katarynka.jpg"),
            CatalogBook.merged(listOf(free), emptyList()).map { it.duration to it.coverURL },
        )
        val unknown = LibraryBook("unknown", "Unknown", "pl", bytes = 1, sha256 = "s")
        assertEquals(listOf(null), CatalogBook.merged(listOf(unknown), emptyList()).map { it.coverURL })
    }

    /** A guest reads the open catalog: the same pages, without an account. */
    @Test fun theOpenCatalogIsAskedForWithoutTheAccount() = runTest {
        server.enqueue(json("""{"books":[${book("first")}],"cursor":"next"}"""))
        server.enqueue(json("""{"books":[${book("second")}],"cursor":null}"""))
        server.enqueue(json(book("lalka", ""","excerpt":"Lorem","chapters":["I"]""")))
        assertEquals("next", client.publicCatalogPage(null).cursor)
        assertEquals(listOf("second"), client.publicCatalogPage("next").books.map { it.id })
        assertEquals("Lorem", client.publicCatalogDetail("lalka").excerpt)
        val requests = List(3) { server.takeRequest() }
        assertEquals(
            listOf(
                "/v1/catalog/public-books",
                "/v1/catalog/public-books?cursor=next",
                "/v1/catalog/public-books/lalka",
            ),
            requests.map { it.path },
        )
        assertEquals(listOf(null, null, null), requests.map { it.getHeader("Authorization") })
    }

    @Test fun catalogDetailAndImportUseTheBookRoutes() = runTest {
        server.enqueue(json(book("lalka", ""","excerpt":"Lorem","chapters":["I","II"],"parentID":null""")))
        val detail = client.catalogDetail("lalka")
        assertEquals(listOf("I", "II"), detail.chapters)
        assertEquals("Lorem", detail.excerpt)
        assertNull(detail.prepared)
        assertEquals("/v1/catalog/books/lalka", server.takeRequest().path)
        server.enqueue(json(job("job-1", "queued")))
        val started = client.importCatalogBook("lalka")
        assertEquals(CloudAlignmentStatus.QUEUED, started.state)
        assertTrue(!started.terminal)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/catalog/books/lalka/import", request.path)
    }

    /** Own audio that is the provider's recording of a prepared catalog book is recognized by the SHA-256 of its files. */
    @Test fun recognitionSendsTheDigestsAndReadsTheBookOrNone() = runTest {
        val digests = listOf("a".repeat(64), "b".repeat(64))
        server.enqueue(json("""{"book":${book("lalka")}}"""))
        val recognized = client.recognize(digests)
        assertEquals("lalka", recognized?.id)
        val request = server.takeRequest()
        assertEquals("POST /v1/catalog/recognize", "${request.method} ${request.path}")
        assertEquals("Bearer access", request.getHeader("Authorization"))
        assertEquals("""{"audio_sha256":["${digests[0]}","${digests[1]}"]}""", request.body.readUtf8())

        // The book has the shape of an item of the catalog list.
        server.enqueue(json("""{"books":[${book("lalka")}],"cursor":null}"""))
        assertEquals(client.catalogPage(null).books.single(), recognized)
        server.takeRequest()

        server.enqueue(json("""{"book":null}"""))
        assertNull(client.recognize(digests))
        server.takeRequest()

        // A refusal is an error for the caller to decide about, not "no such book".
        server.enqueue(json("""{"error":{"code":"INVALID_PARAMETER"}}""", status = 400))
        val refused = runCatching { client.recognize(digests) }.exceptionOrNull() as CloudAlignmentException
        assertEquals("INVALID_PARAMETER", refused.code)
    }

    @Test fun createCarriesTheIdempotencyKeyAndTheExactBody() = runTest {
        server.enqueue(json(job("job-2", "awaiting_upload")))
        val job = client.create("Book", "pl", 1_234, "abc", key = "key-1")
        assertEquals("job-2", job.id)
        assertEquals("Ready to upload", job.statusText)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/book-alignments", request.path)
        assertEquals("key-1", request.getHeader("Idempotency-Key"))
        assertEquals("application/json", request.getHeader("Content-Type"))
        assertEquals("""{"title":"Book","language":"pl","size_bytes":1234,"sha256":"abc"}""", request.body.readUtf8())
    }

    @Test fun uploadPutsTheFileWithExactlyTheSignedHeadersThenCompletes() = runTest {
        val file = folder.newFile("input.zip").apply { writeBytes("zip".toByteArray()) }
        server.enqueue(
            json(
                """{"url":"${server.url(
                    "/bucket/input.zip?X-Amz-Signature=1",
                )}","headers":{"Content-Type":"application/zip","x-amz-meta-sha256":"abc"}}""",
            ),
        )
        server.enqueue(json(""))
        server.enqueue(json(job("job-3", "uploaded")))
        val job = client.upload("job-3", file)
        assertEquals(CloudAlignmentStatus.UPLOADED, job.state)
        val ask = server.takeRequest()
        assertEquals("/v1/book-alignments/job-3/upload", ask.path)
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("/bucket/input.zip?X-Amz-Signature=1", put.path)
        assertEquals("application/zip", put.getHeader("Content-Type"))
        assertEquals("abc", put.getHeader("x-amz-meta-sha256"))
        assertNull(put.getHeader("Authorization"))
        assertEquals("zip", put.body.readUtf8())
        val complete = server.takeRequest()
        assertEquals("POST", complete.method)
        assertEquals("/v1/book-alignments/job-3/complete", complete.path)
    }

    /** The package may be 2 GB: the PUT is sent from the file with its length, and is not bound by the API timeout. */
    @Test fun uploadStreamsTheFileAndHasHoursForIt() = runTest {
        val payload = ByteArray(3 * 1024 * 1024).also { java.util.Random(7).nextBytes(it) }
        val file = folder.newFile("input.zip").apply { writeBytes(payload) }
        server.enqueue(json("""{"url":"${server.url("/bucket/input.zip")}","headers":{}}"""))
        server.enqueue(json(""))
        server.enqueue(json(job("job-4", "uploaded")))
        client.upload("job-4", file)
        server.takeRequest()
        val put = server.takeRequest()
        assertEquals(payload.size.toString(), put.getHeader("Content-Length"))
        assertTrue(put.body.readByteArray().contentEquals(payload))
        assertEquals(6 * 3600 * 1000, client.uploads.callTimeoutMillis)
        assertEquals(120_000, client.uploads.writeTimeoutMillis)
        assertEquals(120_000, client.uploads.readTimeoutMillis)
        assertEquals(25_000, http.callTimeoutMillis)
    }

    @Test fun uploadRefusesAnAddressOffTheAllowlist() = runTest {
        server.enqueue(json("""{"url":"https://evil.example/put","headers":{}}"""))
        val error = runCatching { client.upload("job", folder.newFile("x.zip")) }.exceptionOrNull()
        assertEquals("Invalid artifact address.", error!!.message)
        assertEquals(1, server.requestCount)
    }

    @Test fun jobsArePagedAndSortedNewestFirstAndResultsAreDownloadedAndVerified() = runTest {
        server.enqueue(
            json(
                """{"jobs":[{"job_id":"a","title":"A","language":"pl","status":"succeeded","progress":100,"created_at":1}],"cursor":"c"}""",
            ),
        )
        server.enqueue(
            json(
                """{"jobs":[{"job_id":"b","title":"B","language":"pl","status":"failed","progress":0,""" +
                    """"error_code":"INVALID_AUDIO","created_at":2}],"cursor":null}""",
            ),
        )
        val jobs = client.jobs()
        assertEquals(listOf("b", "a"), jobs.map { it.id })
        assertEquals("INVALID_AUDIO", jobs[0].errorCode)
        assertTrue(jobs[1].succeeded)
        server.takeRequest()
        assertEquals("/v1/book-alignments?cursor=c", server.takeRequest().path)

        val payload = "zip".toByteArray()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        server.enqueue(json("""{"url":"${server.url("/result.zip")}","bytes":3,"sha256":"$sha256"}"""))
        server.enqueue(okhttp3.mockwebserver.MockResponse().setBody(Buffer().write(payload)))
        val downloaded = client.download("a")
        assertEquals("/v1/book-alignments/a/result", server.takeRequest().path)
        assertTrue(downloaded.readBytes().contentEquals(payload))
    }

    @Test fun refusedTokenIsRefreshedOnceAndErrorCodesBecomeMessages() = runTest {
        server.enqueue(json("{}", status = 401))
        server.enqueue(tokens())
        server.enqueue(json(job("j", "aligning")))
        assertEquals("Aligning book", client.status("j").statusText)
        assertEquals(3, server.requestCount)
        repeat(3) { server.takeRequest() }

        server.enqueue(json("{}", status = 403))
        val denied = runCatching { client.status("j") }.exceptionOrNull()
        assertEquals(AccountSessionError.DENIED, (denied as AccountSessionException).error)
        server.takeRequest()

        server.enqueue(json("""{"error":{"code":"SOURCE_CHANGED"}}""", status = 409))
        val changed = runCatching { client.start("j") }.exceptionOrNull() as CloudAlignmentException
        assertEquals("SOURCE_CHANGED", changed.code)
        assertEquals("The source book changed. Refresh the catalog before trying again.", changed.message)
        server.takeRequest()

        server.enqueue(json("oops", status = 502))
        val unknown = runCatching { client.complete("j") }.exceptionOrNull() as CloudAlignmentException
        assertEquals("HTTP_502", unknown.code)
        assertEquals("Cloud alignment is temporarily unavailable. Please try again.", unknown.message)
        assertEquals("Checking status", CloudAlignmentStatus.from("mystery").text)
    }

    private val library = """{"premium":true,"premium_expires_at":2000000000,""" +
        """"free_catalog_books":["lalka","carroll-alicja-w-krainie-czarow"],""" +
        """"model_requests":{"limit":5000,"used":40,"remaining":4960,"resets_at":1801000000},""" +
        """"limits":{"trial_requests":100,"premium_requests":5000,"questions_per_day":30,""" +
        """"page_sentences_per_request":3,"alignment_hours":20,"alignments_per_day":10,""" +
        """"storage_gigabytes":10,"download_gigabytes_per_day":5},""" +
        """"google_purchases":{"account_id":"account","products":["premium"]}}"""

    @Test fun allowanceIsReadAndIsAbsentForOperators() = runTest {
        server.enqueue(json("""{"library":$library}"""))
        val allowance = client.libraryAllowance()!!
        assertEquals(
            ModelRequests(limit = 5000, used = 40, remaining = 4960, resetsAt = 1_801_000_000),
            allowance.modelRequests,
        )
        assertEquals(limits, allowance.limits)
        assertEquals(LibraryAllowance.Offer("account", listOf("premium")), allowance.purchases)
        assertEquals("/v1/me", server.takeRequest().path)
        server.enqueue(json("""{"library":null}"""))
        assertNull(client.libraryAllowance())
    }

    /** What the device keeps of the answer to close catalog books when Premium has ended, also without a connection. */
    @Test fun theAnswerNamesTheCatalogBooksKeptWithoutPremium() = runTest {
        server.enqueue(json("""{"library":$library}"""))
        val allowance = client.libraryAllowance()!!
        assertEquals(listOf("lalka", "carroll-alicja-w-krainie-czarow"), allowance.freeCatalogBooks)
        assertEquals(
            PremiumSnapshot(
                premium = true,
                premiumExpiresAt = 2_000_000_000,
                freeCatalogBooks = listOf("lalka", "carroll-alicja-w-krainie-czarow"),
                checkedAt = 1_800_000_000,
                clock = 1_800_000_000,
                limits = limits,
                modelRequests = ModelRequests(5000, 40, 4960, 1_801_000_000),
                onSale = true,
            ),
            allowance.snapshot(now = 1_800_000_000),
        )
        // Without the store's offer in the answer Premium is not on sale on this device.
        val notSold = library.replace(""","google_purchases":{"account_id":"account","products":["premium"]}""", "")
        server.enqueue(json("""{"library":$notSold}"""))
        assertEquals(false, client.libraryAllowance()!!.snapshot(now = 1).onSale)
        // An answer without the list is not an answer: nothing the device keeps is replaced by a guess.
        val old = library.replace(""""free_catalog_books":["lalka","carroll-alicja-w-krainie-czarow"],""", "")
        server.enqueue(json("""{"library":$old}"""))
        val refused = runCatching { client.libraryAllowance() }.exceptionOrNull() as CloudAlignmentException
        assertEquals(CloudAlignmentClient.INVALID_RESPONSE, refused.code)
    }

    /** The numbers of the plans are the server's; an answer of a server that sends none leaves them unknown. */
    @Test fun thePlanNumbersComeWithTheAnswer() = runTest {
        val bare = """{"premium":false,"free_catalog_books":[],"model_requests":{"limit":100,"used":100,"remaining":0}}"""
        server.enqueue(json("""{"library":$bare}"""))
        val allowance = client.libraryAllowance()!!
        assertNull(allowance.limits)
        assertEquals(ModelRequests(100, 100, 0), allowance.modelRequests)
        assertNull(allowance.snapshot(now = 1).limits)
        // A limit that is half there is not an answer.
        val broken = library.replace(""""alignment_hours":20,""", "")
        server.enqueue(json("""{"library":$broken}"""))
        val refused = runCatching { client.libraryAllowance() }.exceptionOrNull() as CloudAlignmentException
        assertEquals(CloudAlignmentClient.INVALID_RESPONSE, refused.code)
    }

    @Test fun usageIsReadFromItsRoute() = runTest {
        server.enqueue(
            json(
                """{"audio_seconds":{"limit":72000,"used":27000},"jobs_today":{"limit":10,"used":1},""" +
                    """"storage_bytes":{"limit":10000000000,"used":10000004096},"hours_reset_at":1801000000}""",
            ),
        )
        val usage = client.usage()
        assertEquals(CloudAlignmentUsage.Used(72_000, 27_000), usage.audioSeconds)
        assertEquals(CloudAlignmentUsage.Used(10, 1), usage.jobsToday)
        // The result of the last book may take the storage over its limit.
        assertEquals(CloudAlignmentUsage.Used(10_000_000_000, 10_000_004_096), usage.storageBytes)
        assertEquals(1_801_000_000, usage.hoursResetAt)
        val request = server.takeRequest()
        assertEquals("GET /v1/book-alignments/usage", "${request.method} ${request.path}")
    }

    @Test fun aJobNamesTheStorageItHolds() = runTest {
        val stored = job(
            "big",
            "succeeded",
        ).replace(""""error_code":null""", """"error_code":null,"stored_bytes":734003200""")
        server.enqueue(json("""{"jobs":[$stored,${job("draft", "awaiting_upload")}],"cursor":null}"""))
        assertEquals(listOf(734_003_200L, null), client.jobs().sortedBy { it.id }.map { it.storedBytes })
    }

    @Test fun aBookIsDeletedFromTheCloudAndOneBeingSynchronizedIsNot() = runTest {
        server.enqueue(json("""{"deleted":true}"""))
        client.delete("j")
        val request = server.takeRequest()
        assertEquals("DELETE /v1/book-alignments/j", "${request.method} ${request.path}")
        assertEquals(0, request.bodySize)
        assertEquals("Bearer access", request.getHeader("Authorization"))

        server.enqueue(json("""{"error":{"code":"ALIGNMENT_IN_PROGRESS"}}""", status = 409))
        val busy = runCatching { client.delete("j") }.exceptionOrNull() as CloudAlignmentException
        assertEquals("ALIGNMENT_IN_PROGRESS", busy.code)
        assertEquals("A book that is being synchronized cannot be deleted yet.", busy.message)
        // The same code refuses a second start, with the text that fits it.
        server.enqueue(json("""{"error":{"code":"ALIGNMENT_IN_PROGRESS"}}""", status = 409))
        val second = runCatching { client.start("j") }.exceptionOrNull() as CloudAlignmentException
        assertEquals("Another book is being synchronized. Start this one when it is finished.", second.message)

        server.enqueue(json("""{"deleted":false}"""))
        val odd = runCatching { client.delete("j") }.exceptionOrNull() as CloudAlignmentException
        assertEquals(CloudAlignmentClient.INVALID_RESPONSE, odd.code)
    }

    /** `403 STORAGE_LIMIT_REACHED` is not a missing role: the person frees room and sends the book again. */
    @Test fun aFullStorageIsSaidInsteadOfDeniedAccess() = runTest {
        server.enqueue(json("""{"error":{"code":"STORAGE_LIMIT_REACHED"}}""", status = 403))
        val full = runCatching { client.create("Book", "pl", 10, "a".repeat(64), "key") }.exceptionOrNull()
        assertEquals(CloudAlignmentClient.STORAGE_LIMIT_REACHED, (full as CloudAlignmentException).code)
        assertEquals("Your cloud storage is full. Delete a book from the cloud to upload a new one.", full.message)
    }

    private val limits = PlanLimits(
        trialRequests = 100,
        premiumRequests = 5000,
        questionsPerDay = 30,
        pageSentencesPerRequest = 3,
        alignmentHours = 20,
        alignmentsPerDay = 10,
        storageGigabytes = 10,
        downloadGigabytesPerDay = 5,
    )

    @Test fun aClosedCatalogBookHasItsReason() {
        assertNull(LibraryLimit.closing(CatalogBookAccess.State.OPEN))
        assertEquals(LibraryLimit.PREMIUM_ENDED, LibraryLimit.closing(CatalogBookAccess.State.PREMIUM_ENDED))
        assertEquals(LibraryLimit.PREMIUM_CHECK_NEEDED, LibraryLimit.closing(CatalogBookAccess.State.NEEDS_CHECK))
        assertEquals(
            "This catalog book was added with Premium. Renew Premium to keep reading.",
            LibraryLimit.PREMIUM_ENDED.userMessage,
        )
        assertEquals("Connect to the internet to check your Premium.", LibraryLimit.PREMIUM_CHECK_NEEDED.userMessage)
        assertEquals(
            listOf(LibraryLimit.PREMIUM_ENDED, LibraryLimit.PREMIUM_CHECK_NEEDED),
            LibraryLimit.entries.filter { it.closesBook },
        )
    }

    @Test fun aPurchaseIsActivatedByItsToken() = runTest {
        server.enqueue(json("""{"schema_version":1,"library":$library}"""))
        assertTrue(client.activatePurchase("token").premium)
        val purchase = server.takeRequest()
        assertEquals("POST /v1/purchases/google", "${purchase.method} ${purchase.path}")
        assertEquals("""{"purchase_token":"token"}""", purchase.body.readUtf8())
    }

    @Test fun usedUpLimitsAndRefusedPurchasesAreTold() = runTest {
        suspend fun refusal(status: Int, code: String): Throwable? {
            server.enqueue(json("""{"error":{"code":"$code"}}""", status = status))
            return runCatching { client.start("j") }.exceptionOrNull()
        }
        for (limit in LibraryLimit.entries) {
            val code = limit.code ?: continue
            assertEquals(limit, (refusal(403, code) as LibraryLimitException).limit)
        }
        val conflict = refusal(409, "PURCHASE_ACCOUNT_CONFLICT") as PurchaseProblemException
        assertEquals(PurchaseProblem.OTHER_ACCOUNT, conflict.problem)
        val invalid = refusal(400, "INVALID_GOOGLE_PURCHASE") as PurchaseProblemException
        assertEquals(PurchaseProblem.REJECTED, invalid.problem)
        // An outage is not a refusal: the purchase stays paid and is reported again.
        assertTrue(refusal(503, "GOOGLE_STATUS_UNAVAILABLE") is CloudAlignmentException)
    }

    /** Own files are synchronized only with Premium: the draft is refused before anything is uploaded. */
    @Test fun aDraftWithoutPremiumIsRefusedAsALimit() = runTest {
        server.enqueue(json("""{"error":{"code":"PREMIUM_REQUIRED"}}""", status = 403))
        val refused = runCatching { client.create("Book", "pl", 1_234, "abc", key = "key-1") }.exceptionOrNull()
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, (refused as LibraryLimitException).limit)
        assertEquals("Synchronizing your own audio and text is part of Premium.", refused.message)
        assertEquals(LibraryLimit.PREMIUM_REQUIRED, LibraryLimit.fromCode("PREMIUM_REQUIRED"))
        // The month's hours used up are refused at the same place, with their own text.
        server.enqueue(json("""{"error":{"code":"ALIGNMENT_HOURS_LIMIT"}}""", status = 403))
        val usedUp = runCatching { client.create("Book", "pl", 1_234, "abc", key = "key-1") }.exceptionOrNull()
        assertEquals(LibraryLimit.ALIGNMENT_HOURS, (usedUp as LibraryLimitException).limit)
        assertEquals(
            "You have used all synchronization hours for this month. New hours start on the 1st.",
            usedUp.message,
        )
    }

    /** Results, own and of the catalog, share one daily budget of bytes. */
    @Test fun aDownloadOverTheDailyBudgetHasItsOwnText() = runTest {
        server.enqueue(json("""{"error":{"code":"DOWNLOAD_LIMIT_REACHED"}}""", status = 429))
        val refused = runCatching { client.download("a") }.exceptionOrNull() as CloudAlignmentException
        assertEquals("DOWNLOAD_LIMIT_REACHED", refused.code)
        assertEquals("You have reached today's download limit. Try again tomorrow.", refused.message)
        assertEquals("/v1/book-alignments/a/result", server.takeRequest().path)
        assertEquals(1, server.requestCount)
    }

    @Test fun theSizeTextNamesTheTechnicalBound() {
        assertEquals(
            "Audio and text together exceed 2 GB. Choose smaller files.",
            CloudAlignmentClient.message("INPUT_TOO_LARGE"),
        )
    }

    /** Offline, the wizard shows the network text the UI localizes, not the socket exception's own words. */
    @Test fun aDroppedConnectionIsReportedAsANetworkFailure() = runTest {
        server.enqueue(json("{}").setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val error = runCatching { client.status("job-1") }.exceptionOrNull()
        assertTrue(error.toString(), error is CloudAlignmentException)
        assertEquals(HttpFailure.NETWORK.name, (error as CloudAlignmentException).code)
        assertEquals(HttpFailure.NETWORK.userMessage, error.message)
    }
}
