package com.yg.comic.ui.reader

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil3.BitmapImage
import coil3.imageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import com.yg.comic.engine.ImageCache
import com.yg.comic.engine.PdfLive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val MAX_ANALYSIS_HEIGHT = 1024
private const val ANALYSIS_WIDTH = 192

internal fun scanComicBitmap(bitmap: Bitmap): DetectedSplit? {
    val aspect = bitmap.width.toDouble() / bitmap.height
    if (aspect !in .085..2.35 || bitmap.width < 40 || bitmap.height < 30) return null
    val factor = minOf(1.0, ANALYSIS_WIDTH.toDouble() / bitmap.width, MAX_ANALYSIS_HEIGHT.toDouble() / bitmap.height)
    val width = (bitmap.width * factor).roundToInt().coerceAtLeast(1)
    val height = (bitmap.height * factor).roundToInt().coerceAtLeast(1)
    val small = Bitmap.createScaledBitmap(bitmap, width, height, false)
    try {
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        val light = BooleanArray(pixels.size) { i ->
            val color = pixels[i]
            color ushr 24 <= 12 || (color ushr 16 and 255) >= 242 &&
                (color ushr 8 and 255) >= 242 && (color and 255) >= 242
        }
        return detectComicSplit(ComicSplitSample(width, height, aspect, light))
    } finally {
        if (small !== bitmap) small.recycle()
    }
}

/** Coordinates stay tied to the original image; drawing a subset never writes or copies it. */
internal fun comicCropPainter(bitmap: Bitmap, crop: SplitRect?): BitmapPainter {
    if (crop == null || crop == SplitRect.Full) return BitmapPainter(bitmap.asImageBitmap())
    fun at(n: Int, length: Int) = (length.toDouble() * n / SPLIT_UNITS).roundToInt()
    val x = at(crop.left, bitmap.width).coerceIn(0, bitmap.width - 1)
    val y = at(crop.top, bitmap.height).coerceIn(0, bitmap.height - 1)
    val right = at(crop.right, bitmap.width).coerceIn(x + 1, bitmap.width)
    val bottom = at(crop.bottom, bitmap.height).coerceIn(y + 1, bitmap.height)
    return BitmapPainter(bitmap.asImageBitmap(), IntOffset(x, y), IntSize(right - x, bottom - y))
}

/** The editor needs the entire original, at a bounded resolution including tall images. */
internal suspend fun comicSplitPreview(
    context: Context, cache: ImageCache, path: String, rawIndex: Int, isPdf: Boolean,
    pdfPath: String, isNetwork: Boolean, referer: String, width: Int = 960, height: Int = 2400,
): Bitmap? = withContext(Dispatchers.IO) {
    try {
        when {
            isNetwork -> {
                val request = ImageRequest.Builder(context).data(path)
                    .httpHeaders(NetworkHeaders.Builder().apply { if (referer.isNotBlank()) set("Referer", referer) }.build())
                    .allowHardware(false).size(width, height).scale(Scale.FIT).precision(Precision.EXACT).build()
                (context.imageLoader.execute(request).image as? BitmapImage)?.bitmap
            }
            isPdf -> PdfLive.render(context, pdfPath, rawIndex, width, height)
            else -> cache.bitmap(path, width, height)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
