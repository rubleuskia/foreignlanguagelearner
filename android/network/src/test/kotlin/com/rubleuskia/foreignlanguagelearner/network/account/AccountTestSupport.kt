package com.rubleuskia.foreignlanguagelearner.network.account

import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.network.http.HttpExchange
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.net.URLDecoder

/** The fixtures of `AccountSessionTests` and `AccountTranslationClientTests`: the token endpoint and the API share one mock server. */
object AccountTestSupport {
    const val CLIENT_ID = "client"
    const val EMAIL = "operator@example.com"
    private const val SECONDS_IN_MILLIS = 1_000L

    fun config(server: MockWebServer): AccountConfig =
        AccountConfig(clientID = CLIENT_ID, loginUrl = server.url("/"), apiUrl = server.url("/"))

    fun credentials(server: MockWebServer, expired: Boolean = true, isOperator: Boolean = true): AccountCredentials = AccountCredentials(
        clientID = CLIENT_ID,
        apiURL = server.url("/").toString(),
        provider = SignInProvider.GOOGLE,
        subject = "107",
        email = EMAIL,
        name = null,
        isOperator = isOperator,
        accessToken = "old-access",
        refreshToken = "refresh",
        expiresAt = System.currentTimeMillis() + (if (expired) -10 else 900) * SECONDS_IN_MILLIS,
    )

    fun session(
        server: MockWebServer,
        store: AccountCredentialStore,
        client: OkHttpClient = HttpExchange.client(20),
    ): AccountSession = AccountSession(config(server), store, client)

    fun idToken(
        email: String = EMAIL,
        groups: List<String> = listOf("operator"),
        identities: Boolean = true,
        provider: String = "Google",
    ): String {
        val identityList =
            if (identities) """[{"userId":"107","providerName":"$provider","providerType":"$provider"}]""" else "[]"
        val payload = """{"email":"$email","name":"Op","cognito:username":"${provider}_107",""" +
            """"cognito:groups":${groups.joinToString(",", "[", "]") { "\"$it\"" }},"identities":$identityList}"""
        return "e30." + Base64Url.encode(payload.toByteArray()) + ".sig"
    }

    fun tokens(groups: List<String> = listOf("operator"), refreshToken: String? = null): MockResponse {
        val refresh = refreshToken?.let { ""","refresh_token":"$it"""" } ?: ""
        return json(
            """{"access_token":"new-access","id_token":"${idToken(groups = groups)}","expires_in":900$refresh}""",
        )
    }

    fun json(body: String, status: Int = 200): MockResponse = MockResponse().setResponseCode(status).setBody(body)

    /** The `application/x-www-form-urlencoded` fields of a token or revoke request. */
    fun form(request: RecordedRequest): Map<String, String> = request.body.readUtf8().split(
        "&",
    ).filter { it.isNotEmpty() }
        .associate { item ->
            val (key, value) = item.split("=", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
}
