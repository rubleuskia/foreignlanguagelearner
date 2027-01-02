package com.rubleuskia.foreignlanguagelearner.network.http

import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableFailure
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Names this build to the backend: `X-Client: android/<version>/<build>/<release or debug>`. It says nothing about the
 * person or the phone. The backend refuses published versions older than its minimum (docs/OPERATOR_CLOUD.md,
 * "Version of the app").
 */
class ClientVersion(versionName: String, versionCode: Int, debug: Boolean) {
    val header = "android/$versionName/$versionCode/${if (debug) "debug" else "release"}"

    companion object {
        const val HEADER = "X-Client"
    }
}

/** Whether the backend has refused this version of the app. It stays so until the next launch: only an update changes it. */
@Singleton
class AppUpdateGate @Inject constructor() {
    private val mutable = MutableStateFlow(false)
    val required: StateFlow<Boolean> = mutable.asStateFlow()

    fun refuse() {
        mutable.value = true
    }
}

/** `426 UPDATE_REQUIRED`: no request of this version of the app will be served. */
class UpdateRequiredException :
    IOException(HttpFailure.UPDATE_REQUIRED.userMessage),
    LocalizableFailure {
    override val text = LocalizableMessage(HttpFailure.UPDATE_REQUIRED.userMessage)
}

/**
 * Adds the version to the requests to the backend at [host] and turns its refusal into [UpdateRequiredException]. The
 * sign-in pages and the file storage share the client; requests to them pass unchanged.
 */
class ClientVersionInterceptor(
    private val host: String,
    private val version: ClientVersion,
    private val gate: AppUpdateGate,
) : Interceptor {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Refusal(val error: Detail)

    @Serializable
    private data class Detail(val code: String)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != host) return chain.proceed(request)
        val response = chain.proceed(request.newBuilder().header(ClientVersion.HEADER, version.header).build())
        if (response.code == HTTP_UPGRADE_REQUIRED && isRefusal(response)) {
            response.close()
            gate.refuse()
            throw UpdateRequiredException()
        }
        return response
    }

    private fun isRefusal(response: Response): Boolean = try {
        json.decodeFromString(Refusal.serializer(), response.peekBody(MAXIMUM_REFUSAL_BYTES).string()).error.code == UPDATE_REQUIRED
    } catch (@Suppress("SwallowedException") error: IllegalArgumentException) {
        false
    }

    private companion object {
        const val HTTP_UPGRADE_REQUIRED = 426
        const val UPDATE_REQUIRED = "UPDATE_REQUIRED"
        const val MAXIMUM_REFUSAL_BYTES = 4_096L
    }
}
