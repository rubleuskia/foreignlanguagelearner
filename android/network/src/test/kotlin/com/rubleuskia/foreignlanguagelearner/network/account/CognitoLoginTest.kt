package com.rubleuskia.foreignlanguagelearner.network.account

import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.network.account.AccountTestSupport.idToken
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CognitoLoginTest {
    private val login = AccountConfig(
        clientID = "client",
        loginUrl = "https://login.example".toHttpUrl(),
        apiUrl = "https://api.example".toHttpUrl(),
    ).login(SignInProvider.GOOGLE)

    /** The same client, callback and scopes; only the provider of the hosted login differs. */
    @Test fun loginWithAppleGoesStraightToApple() {
        val config = AccountConfig("client", "https://login.example".toHttpUrl(), "https://api.example".toHttpUrl())
        val pkce = CognitoPKCE()
        val apple = pkce.loginUrl(config.login(SignInProvider.APPLE))
        assertEquals("SignInWithApple", apple.queryParameter("identity_provider"))
        val google = pkce.loginUrl(login)
        for (name in google.queryParameterNames - "identity_provider") {
            assertEquals(name, google.queryParameter(name), apple.queryParameter(name))
        }
        assertEquals(login.logoutUrl, config.login(SignInProvider.APPLE).logoutUrl)
    }

    @Test fun loginGoesStraightToGoogleWithPKCE() {
        val pkce = CognitoPKCE()
        val url = pkce.loginUrl(login)
        assertEquals("/oauth2/authorize", url.encodedPath)
        assertEquals("code", url.queryParameter("response_type"))
        assertEquals("client", url.queryParameter("client_id"))
        assertEquals("Google", url.queryParameter("identity_provider"))
        assertEquals("fll://operator/callback", url.queryParameter("redirect_uri"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(pkce.state, url.queryParameter("state"))
        assertTrue(url.queryParameter("scope")!!.split(" ").contains("aws.cognito.signin.user.admin"))
        assertEquals("C", pkce.code("fll://operator/callback?code=C&state=${pkce.state}", login))
        assertThrowsInvalid(pkce, "fll://cloud/callback?code=C&state=${pkce.state}")
        // Cognito ends its redirect with an empty fragment; only a fragment with content is refused.
        assertEquals("C", pkce.code("fll://operator/callback?code=C&state=${pkce.state}#", login))
        assertThrowsInvalid(pkce, "fll://operator/callback?code=C&state=${pkce.state}#x")
        val provider = runCatching {
            pkce.code("fll://operator/callback?error=access_denied&error_description=Denied&state=${pkce.state}", login)
        }.exceptionOrNull()
        assertEquals("access_denied: Denied", (provider as CognitoLoginException.Provider).detail)
        assertEquals("Sign-in failed: access_denied: Denied", provider.message)
    }

    @Test fun pkceCallbackRequiresExactOriginStateAndSingleCode() {
        val pkce = CognitoPKCE()
        assertEquals(43, pkce.verifier.length)
        assertEquals(43, pkce.challenge.length)
        assertNotEquals(pkce.verifier, pkce.challenge)
        assertNotEquals(pkce.state, pkce.verifier)
        assertEquals(pkce.challenge, pkce.loginUrl(login).queryParameter("code_challenge"))
        assertEquals("test+code", pkce.code("fll://operator/callback?state=${pkce.state}&code=test%2Bcode", login))
        for (url in listOf(
            "fll://other/callback?state=${pkce.state}&code=x",
            "fll://operator/other?state=${pkce.state}&code=x",
            "fll://operator/callback?state=wrong&code=x",
            "fll://operator/callback?code=x",
            "fll://operator/callback?state=${pkce.state}&code=x&code=y",
            "fll://operator/callback?state=${pkce.state}&code=",
            "fll://operator/callback?state=${pkce.state}&state=${pkce.state}&code=x",
            "https://operator/callback?state=${pkce.state}&code=x",
        )) {
            assertThrowsInvalid(pkce, url)
        }
    }

    @Test fun challengeIsTheUnpaddedBase64UrlSha256OfTheVerifier() {
        val pkce = CognitoPKCE(verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk", state = "s")
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", pkce.challenge)
    }

    @Test fun formBodyIsSortedAndPercentEncoded() {
        val body = CognitoLogin.form(
            mapOf("redirect_uri" to "fll://operator/callback", "code" to "a+b c"),
        ).toString(Charsets.UTF_8)
        assertEquals("code=a%2Bb%20c&redirect%5Furi=fll%3A%2F%2Foperator%2Fcallback", body)
    }

    @Test fun logoutUrlEndsTheHostedSessionAndReturnsToTheCallback() {
        val url = login.logoutUrl
        assertEquals("/logout", url.encodedPath)
        assertEquals("client", url.queryParameter("client_id"))
        assertEquals("fll://operator/callback", url.queryParameter("logout_uri"))
    }

    @Test fun idTokenClaimsAreReadWithoutASignatureCheck() {
        val claims = AccountSession.Claims.decode(idToken(groups = listOf("operator", "beta")))!!
        assertEquals("operator@example.com", claims.email)
        assertEquals("Op", claims.name)
        assertEquals(listOf("operator", "beta"), claims.groups)
        assertEquals(AccountSession.Claims.Identity("107", "Google"), claims.identity)
        assertNull(AccountSession.Claims.decode(idToken(identities = false))!!.identity)
        // Apple's subject is found the same way; a provider the app does not know is no identity.
        val apple = AccountSession.Claims.decode(idToken(provider = "SignInWithApple"))!!
        assertEquals(AccountSession.Claims.Identity("107", "SignInWithApple"), apple.identity)
        assertNull(AccountSession.Claims.decode(idToken(provider = "Facebook"))!!.identity)
        assertNull(AccountSession.Claims.decode("not.a-jwt"))
        assertNull(AccountSession.Claims.decode("a.!!!.c"))
        val minimal = AccountSession.Claims.decode("e30." + Base64Url.encode("{}".toByteArray()) + ".sig")!!
        assertTrue(minimal.groups.isEmpty())
        assertNull(minimal.identity)
    }

    @Test fun buildConfigDefaultsAreTheIOSValues() {
        val config = AccountConfig.default
        assertEquals("6lsol40jf4jq189v89ar5o73cu", config.clientID)
        assertEquals("https://fll-operator-558378327643.auth.eu-north-1.amazoncognito.com/", config.loginUrl.toString())
        assertEquals("https://5h6q49tdi4.execute-api.eu-north-1.amazonaws.com/", config.apiUrl.toString())
        assertNull(AccountConfig.validated("http://insecure.example"))
        assertNull(AccountConfig.validated("https://host.example/?query=1"))
        assertNull(AccountConfig.validated("https://user:pass@host.example"))
        assertEquals("https://host.example/", AccountConfig.validated("https://host.example")!!.toString())
    }

    private fun assertThrowsInvalid(pkce: CognitoPKCE, url: String) {
        val error = runCatching { pkce.code(url, login) }.exceptionOrNull()
        assertTrue(url, error is CognitoLoginException.InvalidCallback)
    }
}
