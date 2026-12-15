package br.com.xlinx.habblaud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceGateTest {
    @Test fun ignoresTransientAndKeepsSpeechAcrossBriefPause() {
        val gate = VoiceGate()
        repeat(50) { assertFalse(gate.finished(150)) }
        repeat(2) { assertFalse(gate.finished(900)) }
        repeat(8) { assertFalse(gate.finished(300)) }
        assertEquals(-1, gate.start)
        repeat(4) { assertFalse(gate.finished(1200)) }
        assertEquals(45 * 320, gate.start)
        repeat(30) { assertFalse(gate.finished(150)) }
        assertFalse(gate.finished(900))
        repeat(39) { assertFalse(gate.finished(150)) }
        assertTrue(gate.finished(150))
    }
}
