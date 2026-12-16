package br.com.xlinx.habblaud

import androidx.compose.ui.unit.Density
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class MarkdownImagesTest {
    @Test fun chatBitmapIsLimitedButOriginalRemainsAvailable() {
        val image = BufferedImage(4000, 3000, BufferedImage.TYPE_INT_RGB)
        val bytes = ByteArrayOutputStream().use {
            ImageIO.write(image, "png", it)
            it.toByteArray()
        }
        image.flush()

        val chat = assertNotNull(decodeChatImage(bytes, false, Density(2f), null, maxSide = 2048))
        assertEquals(2048f, chat.intrinsicSize.width)
        assertEquals(1536f, chat.intrinsicSize.height)

        val original = assertNotNull(decodeChatImage(bytes, false, Density(2f), null))
        assertEquals(4000f, original.intrinsicSize.width)
        assertEquals(3000f, original.intrinsicSize.height)
    }
}
