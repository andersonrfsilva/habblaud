package br.com.xlinx.habblaud

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal actual fun imageDimensions(bytes: ByteArray): Pair<Int, Int>? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    return bounds.outWidth to bounds.outHeight
}

internal actual fun decodeChatRaster(bytes: ByteArray, width: Int, height: Int, maxSide: Int): ImageBitmap? {
    val sample = Integer.highestOneBit((maxOf(width, height) / maxSide).coerceAtLeast(1))
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    val side = maxOf(bitmap.width, bitmap.height)
    if (side <= maxSide) return bitmap.asImageBitmap()
    return try {
        Bitmap.createScaledBitmap(
            bitmap, (bitmap.width * maxSide / side).coerceAtLeast(1), (bitmap.height * maxSide / side).coerceAtLeast(1), true,
        ).asImageBitmap()
    } finally {
        bitmap.recycle()
    }
}
