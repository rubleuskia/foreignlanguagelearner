package com.rubleuskia.foreignlanguagelearner.network.account

import android.util.Log
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.exchange
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.toOneShotBody
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange.withCallTimeout
import com.rubleuskia.foreignlanguagelearner.network.http.HttpFailure
import com.rubleuskia.foreignlanguagelearner.network.http.HttpReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * The app's single sign-in: Google through the Cognito pool's hosted login (`AccountSession` on iOS).
 * Any Google account can sign in; membership in the pool's `operator` group additionally opens
 * the full library and the operator backend, which the backend confirms on each call.
 *
 * One shared refresh serves every concurrent lease; the generation counter makes sure a refresh that finishes after
 * a sign-out cannot revive the signed-out session.
 */
class AccountSession(
    private val config: AccountConfig = AccountConfig.default,
    private val store: AccountCredentialStore,
    client: OkHttpClient = HttpExchange.client(TOKEN_TIMEOUT_SECONDS),
    private val now: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    /** An access token with the generation it was issued in; `validate` rejects it once the session changed. */
    data class Lease(val token: String, val generation: Int)

    private val client = client.withCallTimeout(TOKEN_TIMEOUT_SECONDS)
    private val deletions = client.withCallTimeout(DELETION_TIMEOUT_SECONDS)
    private val mutex = Mutex()
    private var generation = 0
    private var refreshing: Deferred<AccountCredentials>? = null
    private var refreshID: UUID? = null

    val apiUrl: HttpUrl get() = config.apiUrl

    @Throws(AccountSessionException::class)
    suspend fun credentialsSnapshot(): AccountCredentials? = mutex.withLock { saved() }

    /** True only while a session of an `operator` group member is kept on this device. */
    @Throws(AccountSessionException::class)
    suspend fun isOperator(): Boolean = mutex.withLock { saved()?.isOperator == true }

    /** A session saved for another client or backend is not this app's session. */
    private fun saved(): AccountCredentials? = store.load()?.takeIf {
        it.clientID == config.clientID && it.apiURL == config.apiUrl.toString()
    }

    private fun clear() {
        generation += 1
        refreshing?.cancel()
        refreshing = null
        refreshID = null
        store.save(null)
    }

    /** Completes a sign-in: exchanges the authorization code, keeps the session and returns the provider's identity. */
    @Throws(AccountSessionException::class)
    suspend fun signIn(code: String, verifier: String): AccountIdentity {
        val expected = mutex.withLock {
            clear()
            generation
        }
        val credentials = tokens(
            mapOf(
                "grant_type" to "authorization_code",
                "client_id" to config.clientID,
                "redirect_uri" to config.callbackUrl,
                "code" to code,
                "code_verifier" to verifier,
            ),
            previous = null,
        )
        mutex.withLock {
            if (generation != expected) throw AccountSessionException(AccountSessionError.CHANGED)
            store.save(credentials)
        }
        return AccountIdentity(credentials.provider, credentials.subject, credentials.email, credentials.name)
    }

    /** Keeps a session issued outside the app: debug builds only, see `LiveTestSession` in the app module. */
    @Throws(AccountSessionException::class)
    suspend fun adopt(
        identity: AccountIdentity,
        accessToken: String,
        refreshToken: String,
        expiresAt: Long,
    ) = mutex.withLock {
        clear()
        store.save(
            AccountCredentials(
                clientID = config.clientID,
                apiURL = config.apiUrl.toString(),
                provider = identity.provider,
                subject = identity.subject,
                email = identity.email,
                name = identity.name,
                isOperator = false,
                accessToken = accessToken,
                refreshToken = refreshToken,
                expiresAt = expiresAt,
            ),
        )
    }

    /** Clears the session first, so a late refresh cannot restore it even if revocation fails, then revokes the refresh token. */
    @Throws(AccountSessionException::class)
    suspend fun signOut() {
        val previous = mutex.withLock {
            val value = saved()
            clear()
            value
        }
        if (previous != null) revoke(previous.refreshToken)
    }

    /**
     * Deletes the account on the server (`DELETE /v1/me`) and then the session on this device. After a failure both stay,
     * and the deletion can be repeated.
     */
    @Throws(AccountSessionException::class)
    suspend fun deleteAccount() {
        var lease = lease()
        var code = requestDeletion(lease.token)
        validate(lease)
        if (code == HTTP_UNAUTHORIZED) {
            lease = lease(rejected = lease)
            code = requestDeletion(lease.token)
            validate(lease)
        }
        if (code == HTTP_UNAUTHORIZED) throw AccountSessionException(AccountSessionError.SIGN_IN_REQUIRED)
        if (code != HTTP_OK) throw AccountSessionException(AccountSessionError.NOT_DELETED)
        // The refresh token ended with the account, so there is nothing to revoke.
        mutex.withLock { clear() }
    }

    private suspend fun requestDeletion(token: String): Int {
        val request = Request.Builder()
            .url(apiUrl.newBuilder().addPathSegments("v1/me").build())
            .header("Authorization", "Bearer $token")
            .delete()
            .build()
        return try {
            deletions.exchange(request).code
        } catch (error: IOException) {
            if (HttpExchange.classify(error) == HttpFailure.CANCELLED) coroutineContext.ensureActive()
            throw AccountSessionException(AccountSessionError.NOT_DELETED, error)
        }
    }

    private suspend fun revoke(token: String) {
        val reply = post("oauth2/revoke", mapOf("token" to token, "client_id" to config.clientID))
        if (reply.code != HTTP_OK) throw AccountSessionException(AccountSessionError.UNAVAILABLE)
    }

    @Throws(AccountSessionException::class)
    suspend fun validate(lease: Lease) = mutex.withLock { check(lease) }

    private fun check(lease: Lease) {
        if (generation != lease.generation) throw AccountSessionException(AccountSessionError.CHANGED)
    }

    /** Either a token that is fresh enough, or the refresh (shared with concurrent callers) that will produce one. */
    private sealed class Step {
        class Ready(val lease: Lease) : Step()

        class Refresh(val task: Deferred<AccountCredentials>, val id: UUID, val expected: Int) : Step()
    }

    /**
     * The current access token, refreshed when it has under a minute left or was just rejected (`rejected`). Concurrent
     * callers share one refresh; a refused refresh grant ends the session.
     */
    @Throws(AccountSessionException::class)
    suspend fun lease(rejected: Lease? = null): Lease = when (val step = mutex.withLock { step(rejected) }) {
        is Step.Ready -> step.lease
        is Step.Refresh -> finish(step)
    }

    /** Under [mutex]. */
    private fun step(rejected: Lease?): Step {
        if (rejected != null) check(rejected)
        val saved = saved() ?: throw AccountSessionException(AccountSessionError.SIGN_IN_REQUIRED)
        if (saved.expiresAt - now() > FRESH_MILLIS && saved.accessToken != rejected?.token) {
            return Step.Ready(Lease(saved.accessToken, generation))
        }
        val current = refreshing
        val currentID = refreshID
        if (current != null && currentID != null) return Step.Refresh(current, currentID, generation)
        val fields =
            mapOf(
                "grant_type" to "refresh_token",
                "client_id" to config.clientID,
                "refresh_token" to saved.refreshToken,
            )
        val task = scope.async { tokens(fields, previous = saved) }
        val id = UUID.randomUUID()
        refreshing = task
        refreshID = id
        return Step.Refresh(task, id, generation)
    }

    /** Waits for the shared refresh, then keeps its result unless the session changed meanwhile. */
    private suspend fun finish(step: Step.Refresh): Lease {
        val result = runCatching {
            val next = awaitRefresh(step.task)
            mutex.withLock {
                if (generation != step.expected) throw AccountSessionException(AccountSessionError.CHANGED)
                if (refreshID == step.id) {
                    store.save(next)
                    refreshing = null
                    refreshID = null
                }
                val current = saved() ?: throw AccountSessionException(AccountSessionError.SIGN_IN_REQUIRED)
                Lease(current.accessToken, generation)
            }
        }
        return result.getOrElse { error ->
            mutex.withLock {
                if (generation == step.expected && refreshID == step.id) {
                    refreshing = null
                    refreshID = null
                    if ((error as? AccountSessionException)?.error == AccountSessionError.SIGN_IN_REQUIRED) clear()
                }
            }
            throw error
        }
    }

    /** A refresh cancelled by a sign-out is reported as a changed session, not as cancellation of the waiting caller. */
    private suspend fun awaitRefresh(task: Deferred<AccountCredentials>): AccountCredentials = try {
        task.await()
    } catch (error: CancellationException) {
        coroutineContext.ensureActive()
        throw AccountSessionException(AccountSessionError.CHANGED, error)
    }

    private suspend fun post(path: String, fields: Map<String, String>): HttpReply {
        val request = Request.Builder()
            .url(config.loginUrl.newBuilder().addPathSegments(path).build())
            .post(CognitoLogin.form(fields).toOneShotBody(FORM_TYPE))
            .build()
        return try {
            client.exchange(request)
        } catch (error: IOException) {
            if (HttpExchange.classify(error) == HttpFailure.CANCELLED) coroutineContext.ensureActive()
            throw AccountSessionException(AccountSessionError.UNAVAILABLE, error)
        }
    }

    /**
     * Calls the Cognito token endpoint. A refresh keeps the previous refresh token and identity and re-reads the group
     * membership; a rejected grant means the session ended (revoked, expired or the user was removed).
     */
    private suspend fun tokens(fields: Map<String, String>, previous: AccountCredentials?): AccountCredentials {
        val reply = post("oauth2/token", fields)
        Log.i(TAG, "Token ${fields["grant_type"] ?: "-"} status=${reply.code}")
        if (reply.code != HTTP_OK) throw refused(reply, previous)
        val tokens = runCatching { json.decodeFromString(Tokens.serializer(), reply.text) }.getOrNull()
        val refresh = tokens?.refreshToken ?: previous?.refreshToken
        if (tokens == null || tokens.accessToken.isEmpty() || tokens.expiresIn <= 0 || refresh.isNullOrEmpty()) {
            throw AccountSessionException(AccountSessionError.UNAVAILABLE)
        }
        return credentials(tokens, refresh, tokens.idToken?.let { Claims.decode(it) }, previous)
    }

    private fun refused(reply: HttpReply, previous: AccountCredentials?): AccountSessionException {
        val error = runCatching { json.decodeFromString(OAuthError.serializer(), reply.text) }.getOrNull()?.error
        if (reply.code == HTTP_BAD_REQUEST && error in REJECTED_GRANTS) {
            return AccountSessionException(
                if (previous == null) AccountSessionError.DENIED else AccountSessionError.SIGN_IN_REQUIRED,
            )
        }
        return AccountSessionException(AccountSessionError.UNAVAILABLE)
    }

    private fun credentials(tokens: Tokens, refresh: String, claims: Claims?, previous: AccountCredentials?): AccountCredentials {
        // A refresh keeps whose session it is; a sign-in learns it from the ID token.
        val identity = previous?.let { Claims.Identity(it.subject, it.provider.cognitoName) } ?: claims?.identity
        val provider = SignInProvider.entries.firstOrNull { it.cognitoName == identity?.providerName }
        if (identity == null || provider == null) throw AccountSessionException(AccountSessionError.UNAVAILABLE)
        return AccountCredentials(
            clientID = config.clientID,
            apiURL = config.apiUrl.toString(),
            provider = provider,
            subject = identity.userId,
            email = previous?.email ?: claims?.email,
            name = previous?.name ?: claims?.name,
            isOperator = claims?.groups?.contains(AccountConfig.OPERATOR_GROUP) ?: previous?.isOperator ?: false,
            accessToken = tokens.accessToken,
            refreshToken = refresh,
            expiresAt = now() + (tokens.expiresIn * MILLIS_PER_SECOND).toLong(),
        )
    }

    @Serializable
    private data class Tokens(
        @SerialName("access_token") val accessToken: String,
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("id_token") val idToken: String? = null,
        @SerialName("expires_in") val expiresIn: Double,
    )

    @Serializable
    private data class OAuthError(val error: String? = null)

    /**
     * ID token claims, which came straight from the Cognito token endpoint over TLS. Authority never depends on them:
     * the backend checks the access token.
     */
    @Serializable
    data class Claims(
        val email: String? = null,
        val name: String? = null,
        @SerialName("cognito:groups") val groups: List<String> = emptyList(),
        val identities: List<Identity> = emptyList(),
    ) {
        @Serializable
        data class Identity(val userId: String, val providerName: String)

        /** The provider's own user ID, stable across sign-ins, so the account's local profile is found again. */
        val identity: Identity?
            get() = identities.firstOrNull { item ->
                item.userId.isNotEmpty() && SignInProvider.entries.any { it.cognitoName == item.providerName }
            }

        companion object {
            private const val JWT_SEGMENTS = 3

            /** The payload of a JWT without signature verification; null when it is not a three-part token with JSON claims. */
            fun decode(idToken: String): Claims? {
                val segments = idToken.split(".")
                if (segments.size != JWT_SEGMENTS) return null
                val payload = Base64Url.decode(segments[1]) ?: return null
                return runCatching { json.decodeFromString(serializer(), payload.toString(Charsets.UTF_8)) }.getOrNull()
            }
        }
    }

    companion object {
        private const val TAG = "Login"
        private const val HTTP_OK = 200
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_UNAUTHORIZED = 401
        private const val TOKEN_TIMEOUT_SECONDS = 20L
        private const val DELETION_TIMEOUT_SECONDS = 40L
        private const val FRESH_MILLIS = 60_000L
        private const val MILLIS_PER_SECOND = 1_000.0
        private val REJECTED_GRANTS = setOf("invalid_grant", "unauthorized_client")
        private val FORM_TYPE = "application/x-www-form-urlencoded".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }
    }
}
