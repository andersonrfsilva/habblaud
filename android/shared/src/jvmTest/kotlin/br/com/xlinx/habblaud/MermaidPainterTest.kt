package br.com.xlinx.habblaud

import kotlin.test.Test
import kotlin.test.assertTrue

class MermaidPainterTest {
    @Test fun labelsStayVisibleOverShapesAndOnTransparentBackground() {
        val image = renderTextSvg("""
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 80" font-size="18" text-anchor="middle">
              <rect width="200" height="40" fill="#000"/>
              <text x="100" y="28" fill="#fff" font-weight="bold">Análise</text>
              <text x="100" y="68"><tspan>Revisão</tspan></text>
            </svg>
        """.trimIndent().encodeToByteArray())
        val center = image.width / 2
        for (x in listOf(center - image.width / 8 until center, center until center + image.width / 8)) {
            assertTrue(x.any { i -> (0 until image.height / 2).any { y -> image.getRGB(i, y) == -1 } })
            assertTrue(x.any { i -> (image.height / 2 until image.height).any { y -> image.getRGB(i, y) ushr 24 > 128 } })
        }
    }
}
