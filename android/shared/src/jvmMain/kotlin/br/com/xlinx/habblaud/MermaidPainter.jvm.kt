package br.com.xlinx.habblaud

import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.unit.Density
import com.github.weisj.jsvg.parser.LoaderContext
import com.github.weisj.jsvg.parser.SVGLoader
import com.github.weisj.jsvg.parser.resources.ResourcePolicy
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.ceil
import org.jetbrains.compose.resources.decodeToSvgPainter

private val svgContext = LoaderContext.builder().externalResourcePolicy(ResourcePolicy.DENY_ALL).build()

internal actual fun mermaidPainter(bytes: ByteArray, density: Density): Painter {
    // O SVGDOM do Skiko não desenha <text>. Preserve o vetor original nos demais desenhos.
    val source = bytes.decodeToString()
    require("<!DOCTYPE" !in source && "<!ENTITY" !in source)
    if ("<text" !in source && ":text" !in source) return bytes.decodeToSvgPainter(density)
    return try {
        renderTextSvg(bytes).toPainter()
    } catch (e: LinkageError) {
        // Falhas JNI do Java2D devem acionar a prévia de erro, não encerrar o aplicativo.
        throw IllegalStateException("Java2D indisponível para SVG", e)
    }
}

internal fun renderTextSvg(bytes: ByteArray): BufferedImage {
    val svg = requireNotNull(SVGLoader().load(bytes.inputStream(), null, svgContext))
    val size = svg.size()
    val width = size.width.toDouble()
    val height = size.height.toDouble()
    require(width.isFinite() && height.isFinite() && width > 0 && height > 0)
    // Reserve resolução para ampliar, sem deixar um documento dimensionar o bitmap arbitrariamente.
    val scale = minOf(2.0, 2048.0 / maxOf(width, height))
    val image = BufferedImage(
        ceil(width * scale).toInt().coerceIn(1, 2048),
        ceil(height * scale).toInt().coerceIn(1, 2048),
        BufferedImage.TYPE_INT_ARGB,
    )
    val graphics = image.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.scale(scale, scale)
        svg.render(null, graphics)
    } finally {
        graphics.dispose()
    }
    return image
}
