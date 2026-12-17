package br.com.xlinx.habblaud

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode

internal actual fun imageDimensions(bytes: ByteArray): Pair<Int, Int>? = runCatching {
    val image = Image.makeFromEncoded(bytes)
    try {
        image.width to image.height
    } finally {
        image.close()
    }
}.getOrNull()

internal actual fun decodeChatRaster(bytes: ByteArray, width: Int, height: Int, maxSide: Int): ImageBitmap? =
    Image.makeFromEncoded(bytes).closing { image ->
        val side = maxOf(width, height)
        if (side <= maxSide) return@closing image.toComposeImageBitmap()
        val bitmap = Bitmap()
        val targetWidth = (width * maxSide / side).coerceAtLeast(1)
        val targetHeight = (height * maxSide / side).coerceAtLeast(1)
        if (!bitmap.allocN32Pixels(targetWidth, targetHeight)) {
            bitmap.close()
            return@closing null
        }
        try {
            Canvas(bitmap).closing { canvas ->
                Paint().closing { paint ->
                    paint.blendMode = BlendMode.SRC
                    canvas.drawImageRect(
                        image, Rect.makeWH(width.toFloat(), height.toFloat()),
                        Rect.makeWH(targetWidth.toFloat(), targetHeight.toFloat()), SamplingMode.LINEAR, paint, true,
                    )
                }
            }
            bitmap.asComposeImageBitmap()
        } catch (e: Throwable) {
            bitmap.close()
            throw e
        }
    }

/** Objetos nativos do Skia no iOS não são AutoCloseable. */
internal inline fun <T : org.jetbrains.skia.impl.Managed, R> T.closing(block: (T) -> R): R = try { block(this) } finally { close() }
