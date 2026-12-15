package br.com.xlinx.habblaud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceGateTest {
    @Test fun previewsWhileSpeakingAndOnlyReusesTheLastUninterruptedPause() = runTest {
        val samples = ShortArray(160000)
        val previews = mutableListOf<String>()
        val transcript = LiveTranscript(this, { "${it.size}" }, { previews.add(it) })
        transcript.update(samples, 0, 48000, 0)
        yield()
        assertEquals(listOf("96000"), previews)
        transcript.update(samples, 0, 56000, 20)
        yield()
        transcript.update(samples, 0, 64000, 45)
        yield()
        assertEquals(listOf("96000", "112000"), previews)
        transcript.update(samples, 0, 80000, 0)
        transcript.update(samples, 0, 86400, 20)
        yield()
        assertEquals("172800", transcript.finish(samples, 0, 112000, 100))
        assertEquals(listOf("96000", "112000", "172800"), previews)
    }

    @Test fun neverSendsStaleOrFailedPreview() = runTest {
        val samples = ShortArray(96000)
        val transcript = LiveTranscript(this, { "${it.size}" }, {})
        transcript.update(samples, 0, 32000, 20)
        yield()
        assertEquals("192000", transcript.finish(samples, 0, 96000, 60))
        var first = true
        val retry = LiveTranscript(this, {
            if (first) { first = false; error("offline") }
            "final"
        }, {})
        retry.update(samples, 0, 32000, 20)
        assertEquals("final", retry.finish(samples, 0, 57600, 100))
    }

    @Test fun averagesAbsoluteSignedPcmOnlyWithinPlayedFrames() {
        val pcm = byteArrayOf(0, 0, 0, -128, -1, 127, -1, -1, 0, 0)
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertEquals(0, pcmLevel(samples, 0, 1))
        assertEquals(32768, pcmLevel(samples, 1, 2))
        assertEquals(21845, pcmLevel(samples, 1, 4))
    }

    @Test fun ignoresTransientAndKeepsSpeechAcrossBriefPause() {
        val gate = VoiceGate()
        repeat(50) { assertFalse(gate.finished(150)) }
        repeat(2) { assertFalse(gate.finished(900)) }
        repeat(8) { assertFalse(gate.finished(300)) }
        assertEquals(-1, gate.start)
        repeat(4) { assertFalse(gate.finished(1200)) }
        assertEquals(45 * 320, gate.start)
        repeat(85) { assertFalse(gate.finished(150)) }
        assertFalse(gate.finished(900))
        repeat(99) { assertFalse(gate.finished(150)) }
        assertTrue(gate.finished(150))
    }
}
