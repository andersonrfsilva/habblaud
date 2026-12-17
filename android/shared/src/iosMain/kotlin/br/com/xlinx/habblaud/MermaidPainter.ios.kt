package br.com.xlinx.habblaud

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import kotlin.math.ceil
import org.jetbrains.compose.resources.decodeToSvgPainter
import org.jetbrains.skia.Color
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import org.jetbrains.skia.svg.SVGDOM
import org.jetbrains.skia.svg.SVGLengthUnit

internal actual fun mermaidPainter(bytes: ByteArray, density: Density): Painter {
    // O SVGDOM do Skia não desenha <text>: rasterize as formas e desenhe os rótulos por cima.
    val source = bytes.decodeToString()
    require("<!DOCTYPE" !in source && "<!ENTITY" !in source)
    if ("<text" !in source && ":text" !in source) return bytes.decodeToSvgPainter(density)
    return BitmapPainter(renderTextSvg(source, bytes).toComposeImageBitmap())
}

private fun renderTextSvg(source: String, bytes: ByteArray) = SVGDOM(Data.makeFromBytes(bytes)).closing { dom ->
    // O SVGDOM do Skiko não possui carregador de recursos: referências externas não são buscadas.
    val root = requireNotNull(dom.root)
    val box = root.viewBox
    fun size(length: org.jetbrains.skia.svg.SVGLength, fallback: Float?) =
        if (length.unit == SVGLengthUnit.PERCENTAGE) fallback else length.value
    val width = (size(root.width, box?.width) ?: box?.width ?: 0f).toDouble()
    val height = (size(root.height, box?.height) ?: box?.height ?: 0f).toDouble()
    require(width.isFinite() && height.isFinite() && width > 0 && height > 0)
    // Reserve resolução para ampliar, sem deixar um documento dimensionar o bitmap arbitrariamente.
    val scale = minOf(2.0, 2048.0 / maxOf(width, height))
    val pixelWidth = ceil(width * scale).toInt().coerceIn(1, 2048)
    val pixelHeight = ceil(height * scale).toInt().coerceIn(1, 2048)
    val surface = requireNotNull(Surface.makeRasterN32Premul(pixelWidth, pixelHeight))
    surface.closing {
        val canvas = surface.canvas
        canvas.scale(scale.toFloat(), scale.toFloat())
        dom.setContainerSize(width.toFloat(), height.toFloat())
        dom.render(canvas)
        // viewBox com preserveAspectRatio padrão (xMidYMid meet).
        if (box != null && box.width > 0 && box.height > 0) {
            val fit = minOf(width / box.width, height / box.height)
            canvas.translate(((width - box.width * fit) / 2).toFloat(), ((height - box.height * fit) / 2).toFloat())
            canvas.scale(fit.toFloat(), fit.toFloat())
            canvas.translate(-box.left, -box.top)
        }
        drawSvgText(canvas, parseSvgText(source))
        surface.makeImageSnapshot()
    }
}

private fun drawSvgText(canvas: org.jetbrains.skia.Canvas, runs: List<SvgTextRun>) {
    val regular = FontMgr.default.matchFamilyStyle("Helvetica", FontStyle.NORMAL)
    val bold = FontMgr.default.matchFamilyStyle("Helvetica", FontStyle.BOLD) ?: regular
    Paint().closing { paint ->
        paint.isAntiAlias = true
        for (run in runs) {
            Font(if (run.bold) bold else regular, run.size.toFloat()).closing { font ->
                paint.color = svgColor(run.fill)
                val textWidth = font.measureTextWidth(run.text, paint)
                val x = run.x.toFloat() - when (run.anchor) { "middle" -> textWidth / 2; "end" -> textWidth; else -> 0f }
                val y = run.y.toFloat() + when (run.baseline) {
                    "middle", "central" -> (font.metrics.ascent + font.metrics.descent) / -2f
                    "hanging", "text-before-edge" -> -font.metrics.ascent
                    else -> 0f
                }
                val m = run.matrix
                canvas.save()
                canvas.concat(Matrix33(m[0].toFloat(), m[2].toFloat(), m[4].toFloat(), m[1].toFloat(), m[3].toFloat(), m[5].toFloat(), 0f, 0f, 1f))
                canvas.drawString(run.text, x, y, font, paint)
                canvas.restore()
            }
        }
    }
}

private fun svgColor(value: String?): Int {
    val v = value?.trim()?.lowercase() ?: return Color.BLACK
    if (v.startsWith("#")) {
        val hex = v.drop(1)
        val full = if (hex.length == 3) hex.map { "$it$it" }.joinToString("") else hex
        full.take(6).toLongOrNull(16)?.let { return (0xFF000000 or it).toInt() }
    }
    Regex("""rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)""").find(v)?.let { m ->
        val (r, g, b) = m.destructured
        return Color.makeRGB(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
    }
    return when (v) {
        "white" -> Color.WHITE; "red" -> Color.RED; "green" -> Color.GREEN; "blue" -> Color.BLUE
        "gray", "grey" -> Color.makeRGB(128, 128, 128); "none", "transparent" -> Color.TRANSPARENT
        else -> Color.BLACK
    }
}
