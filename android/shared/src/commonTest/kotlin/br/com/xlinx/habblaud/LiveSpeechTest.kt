package br.com.xlinx.habblaud

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class LiveSpeechTest {
    @Test fun preparesNextWhilePlayingWithoutOverlapOrDelay() = runTest {
        val requests = mutableListOf<String>()
        val starts = mutableListOf<Pair<Long, String>>()
        coroutineScope {
            val speech = LiveSpeech(this, synthesize = {
                requests += it
                delay(200)
                it.encodeToByteArray()
            }, play = {
                starts += testScheduler.currentTime to it.decodeToString()
                delay(1000)
            })
            speech.queue(listOf("Olá.", "Tudo bem?"))
            delay(100)
            speech.queue(listOf("Outra frase.", "x".repeat(400)))
        }
        assertEquals(listOf("Olá. Tudo bem?", "Outra frase.", "x".repeat(400)), requests)
        assertEquals(listOf(200L, 1200L, 2200L).zip(requests), starts)
        assertEquals(3200L, testScheduler.currentTime)
    }

    @Test fun skippingCancelsBothAndSilencesLaterUpdates() = runTest {
        val events = mutableListOf<String>()
        coroutineScope {
            val speech = LiveSpeech(this, synthesize = {
                events += it
                if (it != "A.") try { awaitCancellation() } finally { events += "cancelled" }
                it.encodeToByteArray()
            }, play = {
                try { awaitCancellation() } finally { events += "stopped" }
            })
            speech.queue(listOf("A."))
            launch { delay(50); speech.skip() }
            speech.queue(listOf("B."))
            speech.queue(listOf("C."))
        }
        assertEquals(listOf("A.", "B."), events.take(2))
        assertEquals(setOf("cancelled", "stopped"), events.drop(2).toSet())
    }
}
