package com.rubleuskia.foreignlanguagelearner.core.util

import java.io.InputStream
import java.security.MessageDigest

/** Lower-case hexadecimal SHA-256, as the book package, backup and timing formats carry it. */
object Sha256 {
    private const val BUFFER_BYTES = 64 * 1024

    fun hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    fun hex(text: String): String = hex(text.toByteArray(Charsets.UTF_8))

    /** Streams the whole input; the caller closes it. */
    fun hex(stream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
