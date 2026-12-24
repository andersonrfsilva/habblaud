package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CommandCodeControlsTest {
    private val key = SessionKey("https://host", "commandcode", "a", "s")
    private class Memory : MessageStore {
        var local = MessageLocalState()
        override suspend fun message(key: SessionKey) = local
        override suspend fun updateMessage(key: SessionKey, transform: (MessageLocalState) -> MessageLocalState): MessageLocalState = transform(local).also { local = it }
    }
    private suspend fun TestScope.controller(request: suspend (String, String?) -> String): MessageController {
        val controller = MessageController(request, Memory(), this, { _, _ -> true }, {}, {})
        controller.start(); controller.open(key); controller.state.first { !it.loading }
        return controller
    }
    private fun user(id: String, text: String) = TerminalEntry(id, "user", text)

    @Test fun refusalShowsTheServerReason() = runTest {
        var refuseNow = true
        val controller = controller { path, _ ->
            when {
                path == "/api/messages/c1" -> """{"status":"failed","error":"agente ocupado"}"""
                refuseNow -> throw ApiException(409, detail = "r".repeat(400))
                else -> """{"id":"c1","status":"queued"}"""
            }
        }
        controller.compact("agent"); runCurrent()
        assertEquals(CommandResult("compact", "failed", "r".repeat(300)), controller.state.value.commandResult)
        controller.interrupt("agent"); runCurrent()
        assertEquals("r".repeat(300), controller.state.value.controlError)
        controller.edit("oi"); controller.send("agent"); runCurrent()
        assertEquals("r".repeat(300), controller.state.value.errorDetail)
        refuseNow = false
        controller.compact("agent"); advanceTimeBy(2_001); runCurrent()
        assertEquals("agente ocupado", controller.state.value.commandResult?.error)
        controller.stop()
    }

    @Test fun confirmedStopStaysPendingUntilTheAgentStopsWorking() = runTest {
        val controller = controller { path, _ -> if (path == "/api/messages/control") """{"id":"c1","status":"queued"}""" else """{"status":"delivered"}""" }
        controller.observe(key, "working", emptyList())
        controller.interrupt("agent"); advanceTimeBy(2_001); runCurrent()
        assertTrue(controller.state.value.stopAcknowledged)
        controller.observe(key, "working", emptyList())
        assertTrue(controller.state.value.stopAcknowledged)
        controller.observe(key, "idle", emptyList())
        assertEquals(false, controller.state.value.stopAcknowledged)
        controller.stop()
    }

    @Test fun busyMessageStaysQueuedUntilItShowsUpOrTheAgentIdlesAndIsNeverResent() = runTest {
        var posts = 0
        val controller = controller { _, _ -> posts++; """{"id":"m$posts","status":"delivered"}""" }
        val old = user("1", "continue")
        controller.observe(key, "working", listOf(old))
        controller.edit("continue"); controller.send("agent"); runCurrent()
        assertEquals(listOf("continue"), controller.state.value.queued)
        controller.observe(key, "working", listOf(old, user("2", "continue")))
        assertTrue(controller.state.value.queued.isEmpty())
        controller.edit("outra"); controller.send("agent"); runCurrent()
        assertEquals(listOf("outra"), controller.state.value.queued)
        controller.observe(key, "idle", emptyList())
        assertTrue(controller.state.value.queued.isEmpty())
        assertEquals(2, posts)
        controller.stop()
    }
}
