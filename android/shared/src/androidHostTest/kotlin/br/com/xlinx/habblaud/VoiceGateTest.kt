package br.com.xlinx.habblaud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceGateTest {
    @Test fun stopsAtThreeQueuedBlocksAndTranscribesAllOfThem() = runTest {
        val gate = VoiceGate(3)
        val samples = ShortArray(RATE * 20)
        val release = CompletableDeferred<Unit>()
        val blocks = mutableListOf<Int>()
        val transcript = LiveTranscript(this, {
            blocks.add(it.size)
            release.await()
            "parte${blocks.size}"
        }, {})
        var count = 0
        var frames = 0
        while (!transcript.captureLimited && frames < 65 * 50) {
            assertFalse(gate.finished(900))
            count = gate.roll(samples, count + FRAME, transcript)
            frames++
            yield()
        }
        assertEquals(60 * 50, frames)
        assertEquals(0, count)
        assertTrue(transcript.captureLimited)
        assertEquals(listOf(RATE * 20 * 2), blocks)
        release.complete(Unit)
        assertEquals("parte1 parte2 parte3", transcript.finish(samples, gate.start, count, gate.quiet))
        assertEquals(List(3) { RATE * 20 * 2 }, blocks)
    }
    @Test fun manualStopTranscribesSpeechWithoutWaitingForSilence() = runTest {
        // VoiceWave desenha a onda pela thread principal.
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try { manualStop() } finally { Dispatchers.resetMain() }
    }

    @Test fun manualStopInSteadyNoiseSendsWhatWasCaptured() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val wave = VoiceWave()
            val sent = mutableListOf<Int>()
            val capture = LiveCapture(3, this, wave) { sent.add(it.size); "fala no ruído" }
            repeat(150) { // 3 s de ruído constante: o início de voz nunca é confirmado e o silêncio nunca chega
                capture.samples.fill(150, capture.count, capture.count + FRAME)
                assertFalse(capture.accept(FRAME))
            }
            wave.stopRequested = true
            capture.samples.fill(150, capture.count, capture.count + FRAME)
            assertTrue(capture.accept(FRAME))
            assertEquals("fala no ruído", capture.finish())
            assertEquals(listOf(capture.count * 2), sent)
            // Parar em silêncio não manda áudio nenhum para transcrever.
            val quietWave = VoiceWave()
            val quiet = LiveCapture(3, this, quietWave) { sent.add(it.size); "inventado" }
            repeat(50) { assertFalse(quiet.accept(FRAME)) }
            quietWave.stopRequested = true
            assertTrue(quiet.accept(FRAME))
            assertEquals("", quiet.finish())
            assertEquals(1, sent.size)
        } finally { Dispatchers.resetMain() }
    }

    private suspend fun TestScope.manualStop() {
        val wave = VoiceWave()
        val sent = mutableListOf<Int>()
        val capture = LiveCapture(3, this, wave) { sent.add(it.size); "anotação ditada" }
        repeat(50) { // 1 s de fala contínua, sem pausa
            capture.samples.fill(900, capture.count, capture.count + FRAME)
            assertFalse(capture.accept(FRAME))
        }
        wave.stopRequested = true
        capture.samples.fill(900, capture.count, capture.count + FRAME)
        assertTrue(capture.accept(FRAME))
        assertEquals("anotação ditada", capture.finish())
        assertEquals(1, sent.size)
    }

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

    @Test fun silenceIsMeasuredFromTheLastSpokenFrame() {
        for (seconds in 1..5) {
            val gate = VoiceGate(seconds)
            repeat(4) { assertFalse(gate.finished(900)) }
            repeat(seconds * 50 - 1) { assertFalse(gate.finished(0)) }
            assertFalse(gate.finished(900))
            repeat(seconds * 50 - 1) { assertFalse(gate.finished(0)) }
            assertTrue(gate.finished(0))
        }
    }

    @Test fun longTurnSurvivesIdleBufferContinuousSpeechAndThinkingPause() = runTest {
        val gate = VoiceGate(3)
        val samples = ShortArray(320000)
        val blocks = mutableListOf<Int>()
        val transcript = LiveTranscript(this, {
            blocks.add(it.size)
            "parte${blocks.size}"
        }, {})
        var count = 0
        fun frame(level: Int): Boolean {
            count += 320
            if (gate.finished(level)) return true
            count = gate.roll(samples, count, transcript)
            return false
        }
        repeat(998) { assertFalse(frame(0)) }
        repeat(1002) { assertFalse(frame(900)) }
        repeat(750) { assertFalse(frame(900)) }
        repeat(125) { assertFalse(frame(0)) }
        repeat(100) { assertFalse(frame(900)) }
        repeat(149) { assertFalse(frame(0)) }
        assertTrue(frame(0))
        assertEquals("parte1 parte2 parte3", transcript.finish(samples, gate.start, count, gate.quiet))
        assertEquals(3, blocks.size)
        assertTrue(blocks.all { it in 2..640000 })
    }

    @Test fun averagesAbsoluteSignedPcmOnlyWithinPlayedFrames() {
        val pcm = byteArrayOf(0, 0, 0, -128, -1, 127, -1, -1, 0, 0)
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertEquals(0, pcmLevel(samples, 0, 1))
        assertEquals(32768, pcmLevel(samples, 1, 2))
        assertEquals(21845, pcmLevel(samples, 1, 4))
    }

    @Test fun ignoresTransientAndKeepsSpeechAcrossBriefPause() {
        val gate = VoiceGate(2)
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
