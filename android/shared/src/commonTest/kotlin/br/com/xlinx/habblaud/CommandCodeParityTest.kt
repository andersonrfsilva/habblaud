package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class CommandCodeParityTest {
    private fun item(provider: String = "commandcode", extra: String = ""): SessionItem = assertNotNull(parseSessionItem(
        wireJson.parseToJsonElement(
            """{"id":"agent","kind":"main","provider":"$provider","account":"a","sessionId":"s","status":"idle","canMessage":true,"skillsAvailable":true$extra}""",
        ).jsonObject, "https://host", null, 0,
    ))

    private fun state(item: SessionItem) = ReadingState(
        sessions = listOf(item), selected = item, connection = "connected", messagesAllowed = true, messageGuard = true,
    )

    private class Memory : MessageStore {
        var local = MessageLocalState()
        override suspend fun message(key: SessionKey) = local
        override suspend fun updateMessage(key: SessionKey, transform: (MessageLocalState) -> MessageLocalState): MessageLocalState = transform(local).also { local = it }
    }

    private suspend fun TestScope.controller(key: SessionKey, store: Memory, request: suspend (String, String?) -> String): MessageController {
        val controller = MessageController(request, store, this, { _, _ -> true }, {}, {})
        controller.start(); controller.open(key)
        controller.state.first { !it.loading }
        return controller
    }

    @Test fun skillsOpenForCommandCodeAndOmp() {
        for (provider in listOf("omp", "commandcode")) item(provider).let { assertEquals("agent", state(it).skillAgent(it)) }
        item("claude").let { assertNull(state(it).skillAgent(it)) }
    }

    @Test fun documentAndCloseSendsTheSameRequestOnCommandCode() = runTest {
        val bodies = mutableListOf<String>()
        val controller = controller(item().key, Memory()) { _, body -> body?.let(bodies::add); """{"id":"m1","status":"delivered"}""" }
        controller.documentAndClose("agent"); runCurrent()
        assertTrue("skill://documentar-para-encerrar" in bodies.single())
        controller.stop()
        assertFalse(supportsDocumentClose("zeroclaw"))
    }

    @Test fun serverQueueReplacesTheLocalOneOnlyWhenPresent() {
        val local = ComposerState(queued = listOf("local"))
        assertEquals(listOf("local"), local.queueTexts(item()))
        assertEquals(emptyList(), local.queueTexts(item(extra = ""","queuedMessages":[]""")))
        val queued = item(extra = ""","queuedMessages":[{"id":"m1","text":"oi"},{"id":"m2","text":"oi"},{"id":"m3","text":""}]""")
        // Repetida e só anexo aparecem como o servidor informa; vale também para um app recém-aberto.
        assertEquals(listOf("oi", "oi", ""), ComposerState().queueTexts(queued))
        assertTrue(MessageOperation("m1", "queued").shownInQueue(queued))
        assertFalse(MessageOperation("m1", "failed").shownInQueue(queued))
        assertFalse(MessageOperation("m9", "queued").shownInQueue(queued))
        assertNull(item("omp", ""","queuedMessages":[]""").queuedMessages)
    }

    @Test fun newSessionHasOneRule() {
        val cast = item().copy(castOpened = true, cast = "c")
        assertTrue(canStartNewSession(cast, state(cast), ComposerState()))
        for (busy in listOf(ComposerState(loading = true), ComposerState(sending = true), ComposerState(control = MessageOperation("c", "queued"))))
            assertFalse(canStartNewSession(cast, state(cast), busy))
        cast.copy(status = "working").let { assertFalse(canStartNewSession(it, state(it), ComposerState())) }
        assertFalse(offersNewSession(item()))
        item("omp").copy(status = "working").let { assertTrue(canStartNewSession(it, state(it), ComposerState())) }
    }

    @Test fun stopNoticeReturnsOnReopenButNotOnTheNextTurn() = runTest {
        val key = item().key
        val store = Memory()
        val request: suspend (String, String?) -> String = { _, _ -> """{"id":"c1","status":"delivered"}""" }
        val first = controller(key, store, request)
        first.interrupt("agent"); advanceTimeBy(2_001); runCurrent()
        first.stop()
        val reopened = controller(key, store, request)
        val state = reopened.state.value
        val stoppedAt = assertNotNull(state.control).revision
        assertTrue(state.stopPending(item().copy(status = "working", statusSince = stoppedAt - 1_000)))
        assertFalse(state.stopPending(item().copy(status = "working", statusSince = stoppedAt + 1_000)))
        assertFalse(state.stopPending(item()))
        reopened.stop()
    }

    @Test fun onlyCommandCodeIsTagged() {
        assertEquals("Command Code", commandCodeTag("commandcode"))
        assertNull(commandCodeTag("omp"))
    }

    @Test fun asideFollowsTheServerCapability() = runTest {
        val old = item()
        val new = item(extra = ""","asideDelivery":true""")
        assertFalse(old.asideDelivery)
        assertTrue(new.asideDelivery)
        assertEquals(listOf("followUp", "steer"), deliveryModes("commandcode", old.asideDelivery))
        assertEquals(deliveryModes("omp"), deliveryModes("commandcode", new.asideDelivery))
        for ((supported, expected) in listOf(false to "followUp", true to "aside")) {
            val bodies = mutableListOf<String>()
            val controller = MessageController(
                { _, body -> body?.let(bodies::add); """{"id":"m1","status":"delivered"}""" },
                Memory(), this, { _, _ -> true }, {}, {}, asideDelivery = { supported },
            )
            controller.start(); controller.open(old.key); controller.state.first { !it.loading }
            controller.edit("oi"); controller.send("agent"); runCurrent()
            assertTrue(""""deliverAs":"$expected"""" in bodies.single(), bodies.single())
            controller.stop()
        }
    }

    @Test fun terminalCommandsRunBySlashOnlyWhenTheServerListsThem() = runTest {
        val without = parseSkills("""{"sessionId":"s","skills":[{"name":"test"}]}""", "s")
        val with = parseSkills("""{"sessionId":"s","skills":[],"commands":[{"name":"clear"}]}""", "s")
        for ((catalog, posts) in listOf(without to 0, with to 1)) {
            val bodies = mutableListOf<String>()
            val controller = controller(item().key, Memory()) { _, body -> body?.let(bodies::add); """{"id":"c1","status":"delivered"}""" }
            controller.edit("/clear"); controller.slash("agent", catalog, controller.state.value.draft); runCurrent()
            assertEquals(posts, bodies.size)
            if (posts == 1) assertTrue(""""slash":"/clear"""" in bodies.single(), bodies.single())
            controller.stop()
        }
    }

    @Test fun commandCodePredictionsReachTheComposer() {
        assertEquals(listOf("rode os testes"), item(extra = ""","prediction":["rode os testes"]""").predictions)
    }
}
