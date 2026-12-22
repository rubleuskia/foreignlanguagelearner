package com.rubleuskia.foreignlanguagelearner.ui.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private object CoverCache {
    private const val LIMIT = 32 * 1024 * 1024
    val bitmaps = object : LruCache<String, Bitmap>(LIMIT) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
}

/**
 * A book cover: the file of an imported book, staged or uploaded bytes, else the bundled image
 * (`BookCoverImage` on iOS). Decoding happens off the main thread and the result is cached.
 */
@Composable
fun BookCoverImage(
    modifier: Modifier = Modifier,
    file: File? = null,
    data: ByteArray? = null,
    bundledName: String = "cover-books",
) {
    val key = "${file?.path.orEmpty()}:${data?.contentHashCode() ?: 0}"
    val bitmap by produceState<Bitmap?>(initialValue = CoverCache.bitmaps.get(key), key) {
        if (value != null || (file == null && data == null)) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = data ?: file?.takeIf { it.isFile }?.readBytes() ?: return@runCatching null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        }?.also { CoverCache.bitmaps.put(key, it) }
    }
    Box(modifier.clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        val decoded = bitmap
        if (decoded != null) {
            Image(
                decoded.asImageBitmap(),
                contentDescription = null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else if (file == null && data == null) {
            Image(
                painterResource(BundledCovers.drawable(bundledName)),
                contentDescription = null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
                Icon(
                    Icons.Filled.MenuBook,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
