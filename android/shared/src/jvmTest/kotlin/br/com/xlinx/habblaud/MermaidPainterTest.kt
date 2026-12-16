package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.MERMAID_SVG_MAX_BYTES
import br.com.xlinx.habblaud.data.MermaidSvgCache
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MermaidPainterTest {
    @Test fun largeTextSvgIsRasterizedAtMost2048Pixels() {
        val image = renderTextSvg("""
            <svg xmlns="http://www.w3.org/2000/svg" width="4000" height="3000">
              <text x="10" y="40">Diagrama</text>
            </svg>
        """.trimIndent().encodeToByteArray())
        assertEquals(2048, image.width)
        assertEquals(1536, image.height)
    }

    @Test fun cacheEvictsLeastRecentlyUsedByBytes() {
        HabblaudApi("https://example.com").use { api ->
            val cache = MermaidSvgCache()
            val first = ByteArray(MERMAID_SVG_MAX_BYTES)
            cache[api to "primeiro"] = first
            repeat(7) { cache[api to "diagram-$it"] = ByteArray(MERMAID_SVG_MAX_BYTES) }
            assertSame(first, cache[api to "primeiro"])

            val small = byteArrayOf(1)
            cache[api to "pequeno"] = small
            assertNull(cache[api to "diagram-0"])
            assertSame(first, cache[api to "primeiro"])
            assertSame(small, cache[api to "pequeno"])

            // Substituir e invalidar devolve espaço ao orçamento.
            cache[api to "diagram-1"] = small
            cache.remove(api to "diagram-1", small)
            cache[api to "novo"] = ByteArray(MERMAID_SVG_MAX_BYTES)
            cache[api to "outro"] = ByteArray(MERMAID_SVG_MAX_BYTES - small.size)
            assertEquals(MERMAID_SVG_MAX_BYTES, cache[api to "diagram-2"]?.size)
        }
    }

    @Test fun maskPreservesLabelAndHidesCorners() {
        val image = renderTextSvg("""
            <svg xmlns="http://www.w3.org/2000/svg" width="200" height="100">
              <defs><mask id="m"><ellipse cx="90" cy="50" rx="60" ry="40" fill="white"/></mask></defs>
              <rect width="200" height="100" mask="url(#m)" fill="red"/>
              <text x="60" y="55">Máscara</text>
            </svg>
        """.trimIndent().encodeToByteArray())
        assertTrue(image.getRGB(10, 10) ushr 24 == 0)
        assertTrue(image.getRGB(90, 100) == 0xffff0000.toInt())
        assertTrue((120..245).any { x -> (75..115).any { y -> image.getRGB(x, y) == 0xff000000.toInt() } })
    }

    @Test fun circularClipPreservesGradientAndTransparentExterior() {
        val image = renderTextSvg("""
            <svg xmlns="http://www.w3.org/2000/svg" width="100" height="100">
              <defs>
                <clipPath id="c"><circle cx="50" cy="50" r="40"/></clipPath>
                <linearGradient id="g"><stop stop-color="red"/><stop offset="1" stop-color="blue"/></linearGradient>
              </defs>
              <rect width="100" height="100" clip-path="url(#c)" fill="url(#g)"/>
              <text x="30" y="85">Cor</text>
            </svg>
        """.trimIndent().encodeToByteArray())
        assertTrue(image.getRGB(40, 40) ushr 24 == 0)
        assertTrue(image.getRGB(50, 100) ushr 16 and 255 > 160)
        assertTrue(image.getRGB(150, 100) and 255 > 160)
    }

    @Test fun rotatedNestedViewportClipsOverflowAndKeepsText() {
        val image = renderTextSvg("""
            <svg xmlns="http://www.w3.org/2000/svg" width="200" height="100">
              <g transform="rotate(10 100 50)">
                <svg x="50" y="20" width="100" height="60" viewBox="0 0 100 60" overflow="hidden">
                  <rect x="-50" width="200" height="60" fill="red"/>
                  <text x="18" y="38" font-size="20">Análise</text>
                </svg>
              </g>
            </svg>
        """.trimIndent().encodeToByteArray())
        assertTrue(image.getRGB(50, 80) == 0)
        assertTrue(image.getRGB(120, 80) == 0xffff0000.toInt())
        assertTrue((140..260).any { x -> (70..130).any { y -> image.getRGB(x, y) == 0xff000000.toInt() } })
    }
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
