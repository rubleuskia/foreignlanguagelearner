package com.rubleuskia.foreignlanguagelearner.data.importing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.rubleuskia.foreignlanguagelearner.data.library.BookImportException
import com.rubleuskia.foreignlanguagelearner.data.library.BookPaths
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Covers are bounded, downsampled JPEGs; originals never enter the library (`BookCoverService` on iOS). */
object BookCoverService {
    const val MAXIMUM_BYTES = 16 * 1024 * 1024
    const val MAXIMUM_PIXELS = 1200
    const val JPEG_QUALITY = 75
    const val FILE_NAME = "cover.jpg"

    /** The bundled covers, in the order the picker shows them; drawables of the same names with underscores. */
    val bundled = listOf("cover-books", "cover-white", "cover-leather", "cover-dark", "cover-ornate", "cover-yellow")
    private val imageExtensions = setOf("jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "tif", "tiff", "bmp")
    private const val INVALID = "Choose a valid cover image under 16 MiB."

    fun isCoverPath(path: String): Boolean =
        BookPaths.nameWithoutExtension(path).lowercase() == "cover" && BookPaths.extension(path) in imageExtensions

    /** Decodes any supported image, applies the EXIF orientation, fits it into 1200 px and re-encodes it as JPEG. */
    @Throws(BookImportException::class)
    fun jpeg(data: ByteArray): ByteArray {
        if (data.isEmpty() || data.size > MAXIMUM_BYTES) throw BookImportException(INVALID)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw BookImportException(INVALID)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: throw BookImportException(INVALID)
        val oriented = orient(decoded, orientation(data))
        val fitted = fit(oriented)
        val output = ByteArrayOutputStream()
        if (!fitted.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) {
            throw BookImportException("Could not prepare cover image.")
        }
        return output.toByteArray()
    }

    @Throws(BookImportException::class)
    fun load(source: ImportSource): ByteArray {
        val size = source.size
        if (size != null && size > MAXIMUM_BYTES) throw BookImportException(INVALID)
        val bytes = source.open().use { it.readBytesLimited(MAXIMUM_BYTES.toLong()) ?: throw BookImportException(INVALID) }
        return jpeg(bytes)
    }

    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= MAXIMUM_PIXELS && height / (sample * 2) >= MAXIMUM_PIXELS) sample *= 2
        return sample
    }

    private fun fit(bitmap: Bitmap): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= MAXIMUM_PIXELS) return bitmap
        val scale = MAXIMUM_PIXELS.toFloat() / longest
        val width = maxOf(1, (bitmap.width * scale).toInt())
        val height = maxOf(1, (bitmap.height * scale).toInt())
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }

    private fun orientation(data: ByteArray): Int = runCatching {
        ExifInterface(
            ByteArrayInputStream(data),
        ).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    @Suppress("MagicNumber")
    private fun orient(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}

/** Reads at most [limit] bytes; null when the stream holds more. */
internal fun java.io.InputStream.readBytesLimited(limit: Long): ByteArray? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(BUFFER_SIZE)
    var total = 0L
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        total += read
        if (total > limit) return null
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

internal const val BUFFER_SIZE = 64 * 1024
