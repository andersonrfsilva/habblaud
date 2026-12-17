package br.com.xlinx.habblaud.data

import kotlin.test.Test
import kotlin.test.assertEquals

class FontScaleTest {
    @Test fun stepsWalkTheScaleAndStopAtTheEnds() {
        assertEquals(1.1f, nextFontScale(1f, 1))
        assertEquals(0.9f, nextFontScale(1f, -1))
        assertEquals(2f, nextFontScale(2f, 1))
        assertEquals(0.8f, nextFontScale(0.8f, -1))
        assertEquals(1f, nextFontScale(1.5f, 0))
    }
}
