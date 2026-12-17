package br.com.xlinx.habblaud

import kotlin.test.Test
import kotlin.test.assertEquals

class SvgTextTest {
    @Test
    fun parsesTransformedLabelsAndSkipsDefinitions() {
        val runs = parseSvgText(
            """<svg><defs><text>oculto</text></defs><g transform="translate(10,20)">""" +
                """<text x="5" y="6" text-anchor="middle" style="fill:#fff;font-size:12px"><tspan x="5" dy="1em">A &amp; B</tspan></text></g>""" +
                """<style>text{}</style></svg>""",
        )
        assertEquals(1, runs.size)
        val run = runs.single()
        assertEquals("A & B", run.text)
        assertEquals(18.0, run.y)
        assertEquals("middle", run.anchor)
        assertEquals("#fff", run.fill)
        assertEquals(10.0, run.matrix[4])
        assertEquals(20.0, run.matrix[5])
    }
}
