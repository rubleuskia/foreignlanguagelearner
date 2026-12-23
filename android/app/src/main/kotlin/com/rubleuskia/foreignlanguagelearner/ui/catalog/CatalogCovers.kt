package com.rubleuskia.foreignlanguagelearner.ui.catalog

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.rubleuskia.foreignlanguagelearner.network.cloud.CatalogBook
import com.rubleuskia.foreignlanguagelearner.ui.common.BookCoverImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Catalog covers come from one host over https (`CatalogCard` on iOS); anything else shows the bundled cover. */
internal object CatalogCovers {
    private const val HOST = "wolnelektury.pl"
    private const val TIMEOUT_SECONDS = 30L
    private const val MAXIMUM_BYTES = 5L * 1024 * 1024
    private const val CACHE_BYTES = 24 * 1024 * 1024
    private val client = OkHttpClient.Builder().callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    private val bitmaps = object : LruCache<String, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun allowed(url: String?): Boolean {
        val parsed = url?.toHttpUrlOrNull() ?: return false
        return parsed.scheme == "https" && parsed.host == HOST
    }

    fun cached(url: String): Bitmap? = bitmaps.get(url)

    suspend fun load(url: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                val body = response.body ?: return@use null
                if (!response.isSuccessful || body.contentLength() > MAXIMUM_BYTES) return@use null
                val bytes = body.byteStream().readBytes()
                if (bytes.size > MAXIMUM_BYTES) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        }.getOrNull()?.also { bitmaps.put(url, it) }
    }
}

/** The cover of a catalog book: the Wolne Lektury image, a placeholder while it loads, else the bundled cover. */
@Composable
fun CatalogCover(book: CatalogBook, modifier: Modifier = Modifier) {
    val url = book.coverURL?.takeIf(CatalogCovers::allowed)
    if (url == null) {
        BookCoverImage(modifier, bundledName = book.prepared?.metadata?.coverName ?: "cover-books")
        return
    }
    val bitmap by produceState(initialValue = CatalogCovers.cached(url), url) {
        if (value == null) value = CatalogCovers.load(url)
    }
    Box(modifier.clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        val decoded = bitmap
        if (decoded != null) {
            Image(
                decoded.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Box(
                Modifier.matchParentSize().background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.MenuBook,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
