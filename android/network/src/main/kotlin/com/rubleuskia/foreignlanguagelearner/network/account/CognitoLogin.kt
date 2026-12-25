package com.rubleuskia.foreignlanguagelearner.network.account

import android.util.Log
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.unknownFailure
import okhttp3.HttpUrl
import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** A Cognito hosted sign-in that goes straight to one federated identity provider. */
data class CognitoLogin(
    val loginUrl: HttpUrl,
    val clientID: String,
    val callbackUrl: String,
    val identityProvider: String,
    val scope: String,
) {
    private val callback: URI = URI(callbackUrl)

    /** The hosted-UI sign-out, for "switch account": Custom Tabs share the browser's cookies (see DECISIONS.md). */
    val logoutUrl: HttpUrl
        get() = loginUrl.newBuilder().addPathSegment("logout")
            .addQueryParameter("client_id", clientID)
            .addQueryParameter("logout_uri", callbackUrl)
            .build()

    /** The scheme, host and path a callback must match exactly. */
    val callbackScheme: String? get() = callback.scheme
    val callbackHost: String? get() = callback.host
    val callbackPath: String get() = callback.path.orEmpty()

    companion object {
        /** An `application/x-www-form-urlencoded` body for the OAuth endpoints: sorted keys, all but letters and digits encoded. */
        fun form(fields: Map<String, String>): ByteArray = fields.entries.sortedBy { it.key }
            .joinToString("&") { (key, value) -> "${percentEncode(key)}=${percentEncode(value)}" }
            .toByteArray(Charsets.UTF_8)

        /** `addingPercentEncoding(withAllowedCharacters: .alphanumerics)`. */
        fun percentEncode(value: String): String {
            val out = StringBuilder()
            var index = 0
            while (index < value.length) {
                val point = value.codePointAt(index)
                val length = Character.charCount(point)
                if (Character.isLetterOrDigit(point)) {
                    out.appendCodePoint(point)
                } else {
                    for (byte in value.substring(index, index + length).toByteArray(Charsets.UTF_8)) {
                        val code = byte.toInt()
                        out.append('%').append(HEX[(code shr HEX_SHIFT) and HEX_MASK]).append(HEX[code and HEX_MASK])
                    }
                }
                index += length
            }
            return out.toString()
        }
    }
}

/** Why the hosted sign-in did not return an authorization code. */
sealed class CognitoLoginException(message: String, override val text: LocalizableMessage) :
    Exception(message),
    LocalizableFailure {
    /** The sign-in provider's own error; it names the cause (for example a refused attribute). */
    class Provider(
        val detail: String,
    ) : CognitoLoginException(
        "Sign-in failed" + if (detail.isEmpty()) "." else ": $detail",
        unknownFailure(detail.ifEmpty { "sign-in" }),
    )

    class InvalidCallback(message: String = "Sign-in returned an unexpected response. Try again.") :
        CognitoLoginException(message, LocalizableMessage(message))
}

/** `Data.base64URLEncoded` and its inverse: the alphabet of RFC 4648 §5 without padding. */
object Base64Url {
    fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun decode(value: String): ByteArray? = try {
        Base64.getUrlDecoder().decode(value)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** The verifier and state of one sign-in attempt; both are 32 random bytes in base64url. */
class CognitoPKCE(
    val verifier: String = random(),
    val state: String = random(),
) {
    val challenge: String
        get() = Base64Url.encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun loginUrl(login: CognitoLogin): HttpUrl = login.loginUrl.newBuilder().addPathSegments("oauth2/authorize")
        .addQueryParameter("response_type", "code")
        .addQueryParameter("client_id", login.clientID)
        .addQueryParameter("redirect_uri", login.callbackUrl)
        .addQueryParameter("state", state)
        .addQueryParameter("code_challenge", challenge)
        .addQueryParameter("code_challenge_method", "S256")
        .addQueryParameter("identity_provider", login.identityProvider)
        .addQueryParameter("scope", login.scope)
        .build()

    /** The authorization code of a callback, or why the callback is refused; the code and state are never logged. */
    @Throws(CognitoLoginException::class)
    fun code(callback: String, login: CognitoLogin): String {
        val uri = try {
            URI(callback)
        } catch (_: URISyntaxException) {
            Log.e(TAG, "Login callback rejected: unparsable")
            throw CognitoLoginException.InvalidCallback()
        }
        val items = queryItems(uri.rawQuery)
        val error = items.firstOrNull { it.first == "error" }?.second
        val description = items.firstOrNull { it.first == "error_description" }?.second
        Log.i(
            TAG,
            "Login callback ${uri.scheme ?: "-"}://${uri.host ?: "-"}${uri.path.orEmpty()} " +
                "parameters=${items.joinToString(",") { it.first }} " +
                "state_matches=${items.firstOrNull { it.first == "state" }?.second == state} " +
                "error=${error ?: "-"} description=${description ?: "-"}",
        )
        if (error != null) throw CognitoLoginException.Provider(listOfNotNull(error, description).joinToString(": "))
        // An empty fragment ("...#") is what some providers append to a redirect; it carries nothing.
        val states = items.filter { it.first == "state" }
        val codes = items.filter { it.first == "code" }
        val checks = listOf(
            "scheme" to (uri.scheme == login.callbackScheme),
            "host" to (uri.host == login.callbackHost),
            "path" to (uri.path.orEmpty() == login.callbackPath),
            "fragment" to uri.rawFragment.isNullOrEmpty(),
            "state" to (states.size == 1 && states[0].second == state),
            "code" to (codes.size == 1 && !codes[0].second.isNullOrEmpty()),
        )
        checks.firstOrNull { !it.second }?.let { failed ->
            Log.e(TAG, "Login callback rejected: ${failed.first} fragment_length=${uri.rawFragment?.length ?: -1}")
            throw CognitoLoginException.InvalidCallback()
        }
        return codes[0].second.orEmpty()
    }

    companion object {
        private const val TAG = "Login"
        private const val RANDOM_BYTES = 32

        private fun random(): String = Base64Url.encode(ByteArray(RANDOM_BYTES).also { SecureRandom().nextBytes(it) })

        /** `URLComponents.queryItems`: pairs split on `&` and the first `=`, percent-decoded, `+` left alone. */
        fun queryItems(rawQuery: String?): List<Pair<String, String?>> {
            if (rawQuery.isNullOrEmpty()) return emptyList()
            return rawQuery.split("&").map { item ->
                val separator = item.indexOf('=')
                if (separator < 0) {
                    percentDecode(item) to null
                } else {
                    percentDecode(item.substring(0, separator)) to percentDecode(item.substring(separator + 1))
                }
            }
        }

        private fun percentDecode(value: String): String {
            if (!value.contains('%')) return value
            val bytes = java.io.ByteArrayOutputStream()
            var index = 0
            while (index < value.length) {
                val char = value[index]
                val hex = if (char == '%' && index + ESCAPE_LENGTH <= value.length) {
                    value.substring(index + 1, index + ESCAPE_LENGTH).toIntOrNull(HEX_RADIX)
                } else {
                    null
                }
                if (hex != null) {
                    bytes.write(hex)
                    index += ESCAPE_LENGTH
                } else {
                    bytes.write(char.toString().toByteArray(Charsets.UTF_8))
                    index += 1
                }
            }
            return bytes.toByteArray().toString(Charsets.UTF_8)
        }
    }
}

private const val HEX = "0123456789ABCDEF"
private const val HEX_SHIFT = 4
private const val HEX_MASK = 0x0F
private const val HEX_RADIX = 16

/** `%XX`. */
private const val ESCAPE_LENGTH = 3
