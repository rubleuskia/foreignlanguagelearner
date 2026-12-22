package com.rubleuskia.foreignlanguagelearner.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Validates a download destination without rewriting its path or opaque signing query (`S3ArtifactURL` on iOS). */
object S3ArtifactUrl {
    private val endpoints = listOf(
        "s3.amazonaws.com",
        "s3.eu-north-1.amazonaws.com",
        "s3.dualstack.eu-north-1.amazonaws.com",
    )
    private val bucketPattern = Regex("^[a-z0-9][a-z0-9.-]*[a-z0-9]$")
    private val ipAddress = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+$")
    private const val HTTPS_PORT = 443
    private const val MINIMUM_BUCKET_LENGTH = 3
    private const val MAXIMUM_BUCKET_LENGTH = 63

    fun isAllowed(url: HttpUrl): Boolean {
        if (url.scheme != "https" || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return false
        if (url.port != HTTPS_PORT) return false
        val host = url.host.lowercase()
        val endpoint = endpoints.firstOrNull { host == it || host.endsWith(".$it") } ?: return false
        val path = url.encodedPath.split("/").filter { it.isNotEmpty() }
        if (host == endpoint) return path.size >= 2 && validBucket(path[0])
        val bucket = host.dropLast(endpoint.length + 1)
        return path.isNotEmpty() && validBucket(bucket)
    }

    fun isAllowed(url: String): Boolean = url.toHttpUrlOrNull()?.let(::isAllowed) ?: false

    private fun validBucket(value: String): Boolean =
        value.toByteArray().size in MINIMUM_BUCKET_LENGTH..MAXIMUM_BUCKET_LENGTH &&
            bucketPattern.matches(value) && !value.contains("..") && !ipAddress.matches(value)
}
