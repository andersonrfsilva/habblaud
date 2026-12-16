package br.com.xlinx.habblaud

import androidx.compose.ui.graphics.ImageBitmap
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.skia.Image

internal actual fun imageDimensions(bytes: ByteArray): Pair<Int, Int>? = runCatching {
    val image = Image.makeFromEncoded(bytes)
    try {
        image.width to image.height
    } finally {
        image.close()
    }
}.getOrNull()

internal actual fun decodeChatRaster(bytes: ByteArray, width: Int, height: Int, maxSide: Int): ImageBitmap? =
    bytes.decodeToImageBitmap()
