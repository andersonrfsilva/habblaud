package br.com.xlinx.habblaud

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CastActionsTest {
    @Test fun newCommandCodeCastSendsOnlyRuntime() {
        assertEquals("""{"runtime":"commandcode"}""", newCommandCodeCastBody().toString())
    }

    @Test fun newCommandCodeCastSendsSelectedMember() {
        assertEquals("""{"runtime":"commandcode","cast":"alice"}""", newCommandCodeCastBody("alice").toString())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun jobsPollOnlyWhilePendingAndRefreshOnMenuOrReturn() = runTest {
        val refresh = Channel<Unit>(Channel.CONFLATED)
        var pending = false
        var requests = 0
        fun start() = backgroundScope.launch { pollCastJobs(refresh) { requests++; pending } }

        val foreground = start()
        runCurrent()
        assertEquals(1, requests)
        advanceTimeBy(20_000); runCurrent()
        assertEquals(1, requests)

        refresh.send(Unit)
        runCurrent()
        assertEquals(2, requests)
        pending = true
        refresh.send(Unit)
        runCurrent()
        assertEquals(3, requests)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(4, requests)
        pending = false
        advanceTimeBy(5_000); runCurrent()
        assertEquals(5, requests)
        advanceTimeBy(20_000); runCurrent()
        assertEquals(5, requests)

        foreground.cancel()
        start()
        runCurrent()
        assertEquals(6, requests)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun unauthorizedStopsPollingUntilReconnected() = runTest {
        val refresh = Channel<Unit>(Channel.CONFLATED)
        var requests = 0
        backgroundScope.launch { pollCastJobs(refresh) { requests++; null } }
        runCurrent()
        refresh.send(Unit)
        advanceTimeBy(20_000); runCurrent()
        assertEquals(1, requests)
    }
}
