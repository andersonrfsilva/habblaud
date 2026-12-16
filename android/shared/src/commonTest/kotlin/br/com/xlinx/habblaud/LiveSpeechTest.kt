package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ReadingState
import br.com.xlinx.habblaud.data.SessionItem
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.TerminalEntry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LiveSpeechTest {
    private val prompt = TerminalEntry("u", "user", "Oi")
    private val item = SessionItem(SessionKey("https://example.test", "omp", "default", "s"),
        "a", "Sessão", null, "busy", null)

    @Test fun emptyIdleTurnSettlesWithoutWaitingForText() = runTest {
        val entries = listOf(prompt, TerminalEntry("tool", "tool", "pwd"))
        val state = MutableStateFlow(ReadingState(selected = item.copy(status = "idle"),
            entries = entries, connection = "connected", snapshotReady = true))
        val spoken = mutableListOf<String>()
        val turn = launch {
            awaitLiveReply(state, MutableStateFlow(emptyMap()), MutableStateFlow(true), MutableStateFlow(false),
                LiveReply(emptyList(), prompt.text), { spoken += it }, testScheduler.timeSource)
        }
        advanceTimeBy(1200)
        assertFalse(turn.isCompleted)
        runCurrent()
        assertTrue(turn.isCompleted)
        assertTrue(spoken.isEmpty())
    }

    @Test fun staleIdleAfterPromptDoesNotFinishUntilAgentHasWorked() = runTest {
        val state = MutableStateFlow(ReadingState(selected = item.copy(status = "idle"), entries = listOf(prompt),
            connection = "connected", snapshotReady = true))
        val turn = launch {
            awaitLiveReply(state, MutableStateFlow(emptyMap()), MutableStateFlow(true), MutableStateFlow(false),
                LiveReply(emptyList(), prompt.text), {}, testScheduler.timeSource)
        }
        advanceTimeBy(10_000)
        assertFalse(turn.isCompleted)
        state.value = state.value.copy(selected = item)
        runCurrent()
        state.value = state.value.copy(selected = item.copy(status = "idle"))
        advanceTimeBy(1_201)
        assertTrue(turn.isCompleted)
    }

    @Test fun pauseDoesNotConsumeReplyBudgetAndPendingPermissionKeepsTurnOpen() = runTest {
        val state = MutableStateFlow(ReadingState(selected = item, entries = listOf(prompt),
            connection = "connected", snapshotReady = true))
        val paused = MutableStateFlow(false)
        val turn = launch {
            awaitLiveReply(state, MutableStateFlow(emptyMap()), MutableStateFlow(true), paused,
                LiveReply(emptyList(), prompt.text), {}, testScheduler.timeSource)
        }
        advanceTimeBy(290_000)
        paused.value = true
        advanceTimeBy(400_000)
        assertFalse(turn.isCompleted)
        state.value = state.value.copy(selected = item.copy(status = "waiting", permission = true))
        paused.value = false
        advanceTimeBy(400_000)
        assertFalse(turn.isCompleted)
        state.value = state.value.copy(selected = item.copy(status = "idle"))
        advanceTimeBy(1_201)
        assertTrue(turn.isCompleted)
    }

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
