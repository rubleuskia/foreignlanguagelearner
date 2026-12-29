package com.rubleuskia.foreignlanguagelearner.network.account

import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.network.BookDownloadService
import com.rubleuskia.foreignlanguagelearner.network.BuiltinLibraryService
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.credentials
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.form
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.idToken
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.json
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.session
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.tokens
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class AccountSessionTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val client = HttpExchange.client(20)

    @After fun shutdown() = server.shutdown()

    private fun library(session: AccountSession): BuiltinLibraryService {
        val downloads =
            BookDownloadService(BookDownloadService.defaultClient(), folder.root) { it.host == server.hostName }
        return BuiltinLibraryService(downloads, client, server.url("/").toString(), session)
    }

    @Test fun expiredSessionRefreshesAndSurvivesRelaunchWithoutPassword() = runTest {
        val store = MemoryAccountCredentialStore(credentials(server))
        server.enqueue(tokens())
        val lease = session(server, store, client).lease()
        assertEquals("new-access", lease.token)
        val request = server.takeRequest()
        assertEquals("/oauth2/token", request.path)
        assertEquals(
            mapOf("grant_type" to "refresh_token", "client_id" to "client", "refresh_token" to "refresh"),
            form(request),
        )
        assertNull(request.getHeader("Authorization"))
        assertEquals("application/x-www-form-urlencoded", request.getHeader("Content-Type"))
        assertEquals("refresh", store.value?.refreshToken)
        val next = session(server, store, client).lease()
        assertEquals(lease.token, next.token)
        assertEquals(1, server.requestCount)
    }

    @Test fun deletingTheAccountRefreshesARejectedTokenAndEndsTheSession() = runTest {
        val fresh = credentials(server).copy(expiresAt = System.currentTimeMillis() + 900_000)
        val store = MemoryAccountCredentialStore(fresh)
        server.enqueue(json("{}").setResponseCode(401))
        server.enqueue(tokens())
        server.enqueue(json("""{"deleted":true}"""))
        session(server, store, client).deleteAccount()
        assertNull(store.value)
        val requests = List(3) { server.takeRequest() }
        assertEquals(listOf("/v1/me", "/oauth2/token", "/v1/me"), requests.map { it.path })
        assertEquals("DELETE", requests[2].method)
        assertEquals("Bearer new-access", requests[2].getHeader("Authorization"))
    }

    @Test fun aFailedDeletionKeepsTheSession() = runTest {
        val fresh = credentials(server).copy(expiresAt = System.currentTimeMillis() + 900_000)
        val store = MemoryAccountCredentialStore(fresh)
        server.enqueue(json("{}").setResponseCode(500))
        val error = runCatching { session(server, store, client).deleteAccount() }.exceptionOrNull()
        assertEquals(AccountSessionError.NOT_DELETED, (error as AccountSessionException).error)
        assertNotNull(store.value)
    }

    @Test fun anyGoogleAccountSignsInWithItsGoogleSubjectAndGroups() = runTest {
        for (groups in listOf(listOf("operator"), emptyList())) {
            val store = MemoryAccountCredentialStore()
            server.enqueue(
                json(
                    """{"access_token":"access","refresh_token":"new-refresh","id_token":"${idToken(
                        groups = groups,
                    )}","expires_in":900}""",
                ),
            )
            val session = session(server, store, client)
            val identity = session.signIn(code = "C", verifier = "V")
            assertEquals(AccountIdentity(SignInProvider.GOOGLE, "107", "operator@example.com", "Op"), identity)
            assertEquals(SignInProvider.GOOGLE, store.value?.provider)
            assertEquals("new-refresh", store.value?.refreshToken)
            assertEquals(groups.isNotEmpty(), session.isOperator())
            val request = server.takeRequest() // No role probe: authority stays with the backend.
            assertEquals(
                mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to "client",
                    "redirect_uri" to "fll://operator/callback",
                    "code" to "C",
                    "code_verifier" to "V",
                ),
                form(request),
            )
        }
        assertEquals(2, server.requestCount)
    }

    /**
     * The same hosted login with `identity_provider=SignInWithApple`: the profile is Apple's, the one the iPhone opens for
     * the same Apple Account, and a refresh keeps whose session it is.
     */
    @Test fun signInWithAppleKeepsAnAppleSession() = runTest {
        val store = MemoryAccountCredentialStore()
        val apple = idToken(groups = emptyList(), provider = "SignInWithApple")
        server.enqueue(
            json("""{"access_token":"access","refresh_token":"refresh","id_token":"$apple","expires_in":1}"""),
        )
        val session = session(server, store, client)
        val identity = session.signIn(code = "C", verifier = "V")
        assertEquals(AccountIdentity(SignInProvider.APPLE, "107", "operator@example.com", "Op"), identity)
        assertEquals(
            AccountProfile.account(SignInProvider.APPLE, "107", "operator@example.com", "Op"),
            identity.profile,
        )
        assertTrue(identity.profile.id.startsWith("apple-"))
        assertEquals(identity.profile, store.value?.profile)

        // The token has expired: the refresh answers without identities, as Cognito does for a linked user.
        server.enqueue(
            json("""{"access_token":"new-access","id_token":"${idToken(identities = false)}","expires_in":900}"""),
        )
        assertEquals("new-access", session.lease().token)
        assertEquals(SignInProvider.APPLE, store.value?.provider)
        assertEquals("107", store.value?.subject)
    }

    /** The stored session names its provider in the words of iOS. */
    @Test fun theStoredSessionNamesItsProvider() {
        val json = Json { ignoreUnknownKeys = true }
        val stored = credentials(server).copy(provider = SignInProvider.APPLE)
        val text = json.encodeToString(AccountCredentials.serializer(), stored)
        assertTrue(text, text.contains(""""provider":"apple""""))
        assertEquals(stored, json.decodeFromString(AccountCredentials.serializer(), text))
    }

    @Test fun signInWithoutGoogleIdentityIsNotSaved() = runTest {
        val store = MemoryAccountCredentialStore()
        val payload = Base64Url.encode("""{"email":"a@example.com"}""".toByteArray())
        server.enqueue(
            json(
                """{"access_token":"access","refresh_token":"refresh","id_token":"e30.$payload.sig","expires_in":900}""",
            ),
        )
        val error = runCatching { session(server, store, client).signIn("C", "V") }.exceptionOrNull()
        assertEquals(AccountSessionError.UNAVAILABLE, (error as AccountSessionException).error)
        assertNull(store.value)
    }

    @Test fun refreshReadsGroupMembershipAgain() = runTest {
        val store = MemoryAccountCredentialStore(credentials(server, isOperator = true))
        server.enqueue(tokens(groups = emptyList()))
        session(server, store, client).lease()
        assertEquals(false, store.value?.isOperator)
        assertEquals("107", store.value?.subject)
    }

    @Test fun temporaryRefreshFailurePreservesSessionButRevocationClearsIt() = runTest {
        val store = MemoryAccountCredentialStore(credentials(server))
        server.enqueue(json("{}").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(json("""{"error":"invalid_grant"}""", status = 400))
        val session = session(server, store, client)
        val first = runCatching { session.lease() }.exceptionOrNull()
        assertEquals(AccountSessionError.UNAVAILABLE, (first as AccountSessionException).error)
        assertNotNull(store.value)
        val second = runCatching { session.lease() }.exceptionOrNull()
        assertEquals(AccountSessionError.SIGN_IN_REQUIRED, (second as AccountSessionException).error)
        assertNull(store.value)
    }

    @Test fun storedSessionOfAnotherClientOrBackendIsIgnored() = runTest {
        val foreign = credentials(server, expired = false).copy(apiURL = "https://other.example")
        val session = session(server, MemoryAccountCredentialStore(foreign), client)
        val error = runCatching { session.lease() }.exceptionOrNull()
        assertEquals(AccountSessionError.SIGN_IN_REQUIRED, (error as AccountSessionException).error)
        assertFalse(session.isOperator())
        assertEquals(0, server.requestCount)
    }

    @Test fun libraryRefreshesAfter401AndRetriesOnlyOneGet() = runTest {
        val store = MemoryAccountCredentialStore(credentials(server, expired = false))
        server.enqueue(json("{}", status = 401))
        server.enqueue(tokens())
        server.enqueue(json("""{"books":[]}"""))
        val listing = library(session(server, store, client)).listing()
        assertTrue(listing.books.isEmpty())
        assertTrue(listing.full)
        val first = server.takeRequest()
        val refresh = server.takeRequest()
        val second = server.takeRequest()
        assertEquals(
            listOf(
                "/v1/library/books",
                "/oauth2/token",
                "/v1/library/books",
            ),
            listOf(first, refresh, second).map {
                it.path
            },
        )
        assertEquals(
            listOf("Bearer old-access", "Bearer new-access"),
            listOf(first, second).map {
                it.getHeader("Authorization")
            },
        )
    }

    @Test fun signedOutLibraryListsFreeBooksWithoutAuthorization() = runTest {
        for (stored in listOf(null, credentials(server, expired = false, isOperator = false))) {
            server.enqueue(
                json(
                    """{"books":[{"id":"saint-exupery-maly-ksiaze","title":"Mały Książę","language":"pl","bytes":1,"sha256":"x"}]}""",
                ),
            )
            val listing = library(session(server, MemoryAccountCredentialStore(stored), client)).listing()
            assertEquals(listOf("saint-exupery-maly-ksiaze"), listing.books.map { it.id })
            assertFalse(listing.full)
            val request = server.takeRequest()
            assertEquals("/v1/library/free-books", request.path)
            assertNull(request.getHeader("Authorization"))
        }
    }

    @Test fun second401DoesNotLoopAnd403DoesNotRefresh() = runTest {
        for (status in listOf(401, 403)) {
            val store = MemoryAccountCredentialStore(credentials(server, expired = false))
            val before = server.requestCount
            if (status == 401) {
                server.enqueue(json("{}", status = 401))
                server.enqueue(tokens())
                server.enqueue(json("{}", status = 401))
            } else {
                server.enqueue(json("{}", status = 403))
            }
            val error = runCatching { library(session(server, store, client)).listing() }.exceptionOrNull()
            val expected = if (status == 401) AccountSessionError.SIGN_IN_REQUIRED else AccountSessionError.DENIED
            assertEquals(expected, (error as AccountSessionException).error)
            val paths = (before until server.requestCount).map { server.takeRequest().path }
            assertEquals(if (status == 401) 3 else 1, paths.size)
            assertEquals(if (status == 401) 1 else 0, paths.count { it == "/oauth2/token" })
        }
    }

    @Test fun concurrentExpiredRequestsShareOneSuccessfulRefresh() = runTest {
        val store = MemoryAccountCredentialStore(credentials(server))
        server.enqueue(tokens().setBodyDelay(150, TimeUnit.MILLISECONDS))
        val session = session(server, store, client)
        val first = async { session.lease() }
        val second = async { session.lease() }
        assertEquals(listOf("new-access", "new-access"), listOf(first.await().token, second.await().token))
        assertEquals(1, server.requestCount)
    }

    @Test fun concurrentExpiredRequestsShareRefreshAndLogoutCannotBeUndone() = runTest {
        val store = MemoryAccountCredentialStore(credentials(server))
        server.enqueue(tokens().setBodyDelay(300, TimeUnit.MILLISECONDS))
        server.enqueue(json("{}"))
        val session = session(server, store, client)
        val first = async { runCatching { session.lease() } }
        val second = async { runCatching { session.lease() } }
        while (server.requestCount == 0) yield()
        session.signOut()
        val errors = listOf(first, second).map { it.await().exceptionOrNull() }
        assertTrue(errors.all { (it as? AccountSessionException)?.error == AccountSessionError.CHANGED })
        assertNull(store.value)
        assertEquals(2, server.requestCount) // One shared refresh and one revocation.
        server.takeRequest()
        val revoke = server.takeRequest()
        assertEquals("/oauth2/revoke", revoke.path)
        assertEquals(mapOf("token" to "refresh", "client_id" to "client"), form(revoke))
    }

    @Test fun signOutClearsSecretsBeforeRevocationAndReportsARefusedRevoke() = runTest {
        val store = MemoryAccountCredentialStore(credentials(server, expired = false))
        server.enqueue(json("{}", status = 500))
        val session = session(server, store, client)
        val error = runCatching { session.signOut() }.exceptionOrNull()
        assertEquals(AccountSessionError.UNAVAILABLE, (error as AccountSessionException).error)
        assertNull(store.value)
    }
}
