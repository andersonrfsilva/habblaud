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
    @Test fun boundSessionResumesInCwd() {
        val item = br.com.xlinx.habblaud.data.SessionItem(
            br.com.xlinx.habblaud.data.SessionKey("https://host", "omp", "account", "abcde123-1234"),
            null, "title", "/project", "offline", null, resumeProject = "/cwd", hasProjectBinding = true,
        )
        assertEquals("""{"room":"/cwd","session":"abcde123-1234","account":"account"}""", resumeCastBody(item, false).toString())
        assertEquals("""{"mode":"resume","room":"/cwd","session":"abcde123-1234","account":"account"}""", resumeCastBody(item, true).toString())
    }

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

    @Test fun commandCodeBodiesCarryOnlyWhatTheServerAccepts() {
        val closed = br.com.xlinx.habblaud.data.SessionItem(
            br.com.xlinx.habblaud.data.SessionKey("https://host", "commandcode", "account", "abcde123-1234"),
            null, "title", "/project", "offline", null,
        )
        assertEquals("""{"runtime":"commandcode","session":"abcde123-1234","room":"/project","cast":"alice"}""", resumeCastBody(closed, true, "alice").toString())
        assertEquals("""{"runtime":"commandcode","session":"abcde123-1234","room":"/project"}""", resumeCastBody(closed, false).toString())
        assertEquals(true, canResumeCast(closed, "omp"))
        assertEquals("""{"runtime":"commandcode","replace":"agent"}""", replaceCommandCodeCastBody("agent").toString())
        assertEquals("""{"runtime":"commandcode","model":"gpt-6.2-sol","cast":"alice"}""", newCommandCodeCastBody("alice", "gpt-6.2-sol").toString())
        assertEquals(CommandCodeModels(emptyList(), emptySet()), parseCommandCodeModels("""{"zdr":true}"""))
        assertEquals(CommandCodeModels(listOf("a", "b"), setOf("b")), parseCommandCodeModels("""{"zdr":false,"models":["a","b"],"nonZdrModels":["b"]}"""))
    }

    @Test fun failedJobShowsTheServerReasonCappedAt300() {
        val jobs = listOf(kotlinx.serialization.json.buildJsonObject {
            put("cast", kotlinx.serialization.json.JsonPrimitive("alice"))
            put("error", kotlinx.serialization.json.JsonPrimitive("x".repeat(400)))
        })
        assertEquals(300, castJobError(jobs, "alice")?.length)
        assertEquals(null, castJobError(jobs, "bob"))
    }

    @Test fun closedCommandCodeSessionKeepsItsCharacterDespiteTheMemberAccount() {
        val member = br.com.xlinx.habblaud.data.wireJson.parseToJsonElement("""{"id":"alice","account":"omp","last":{"room":"abcde123-1234"}}""") as kotlinx.serialization.json.JsonObject
        val key = br.com.xlinx.habblaud.data.SessionKey("https://host", "commandcode", "cc", "abcde123-1234")
        assertEquals(member, br.com.xlinx.habblaud.data.castOwner(listOf(member), key))
    }
}
