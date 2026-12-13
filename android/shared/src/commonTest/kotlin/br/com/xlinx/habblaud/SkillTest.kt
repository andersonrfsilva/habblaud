package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class SkillTest {
    private val key = SessionKey("https://example.test", "omp", "acct", "current")

    @Test fun insertsUnicodeNamespaceWithoutReplacingTheRequest() {
        assertEquals("Use skill://agência/revisão-final\n", skillDraft("", "agência/revisão-final", false))
        assertEquals("Use skill://agência/revisão-final\n  pedido\n🙂", skillDraft("/  pedido\n🙂", "agência/revisão-final", true))
        assertEquals("Use skill://pasta/revisão\n/verbatim", skillDraft("/verbatim", "pasta/revisão", false))
    }

    @Test fun referenceCountsTowardTheSameLimitWithoutTruncatingTheDraft() {
        val text = "🙂".repeat((MESSAGE_TEXT_LIMIT - "Use skill://x\n".length) / 2)
        assertEquals(MESSAGE_TEXT_LIMIT, assertNotNull(skillDraft("/$text", "x", true)).length)
        assertNull(skillDraft("/$text", "x", false))
        assertNull(skillDraft(text + "a", "x", false))
    }

    @Test fun catalogRejectsLateResponsesAndPathLikeNamesButAllowsEmpty() {
        assertTrue(parseSkills("""{"sessionId":"current","skills":[]}""", "current").isEmpty())
        assertEquals("session_changed", assertFailsWith<ApiException> {
            parseSkills("""{"sessionId":"stale","skills":[{"name":"private"}]}""", "current")
        }.code)
        assertFailsWith<IllegalArgumentException> {
            parseSkills("""{"sessionId":"current","skills":[{"name":"../private"}]}""", "current")
        }
        val items = parseSkills("""{"sessionId":"current","skills":[{"name":"equipe/revisão~2","description":"Redação técnica"}]}""", "current")
        assertEquals("equipe/revisão~2", items.single().name)
        assertTrue(items.single().matches("REDAÇÃO"))
        assertTrue(items.single().matches("REVISÃO"))
        assertFalse(items.single().matches("outra"))
    }

    @Test fun onlyConnectedAuthorizedLiveMainOmpCanOpenSkills() {
        fun item(provider: String = "omp", kind: String = "main", advertised: Boolean = true): SessionItem {
            val body = """{"id":"agent","provider":"$provider","kind":"$kind","account":"acct","sessionId":"current","canMessage":true${if (advertised) ",\"skillsAvailable\":true" else ""}}"""
            return assertNotNull(parseSessionItem(wireJson.parseToJsonElement(body).jsonObject, key.origin, null, 0))
        }
        val live = item()
        val state = ReadingState(sessions = listOf(live), selected = live, connection = "connected", messagesAllowed = true, messageGuard = true)
        assertEquals("agent", state.skillAgent(live))
        assertNull(state.copy(connection = "offline").skillAgent(live))
        assertNull(state.copy(messagesAllowed = false).skillAgent(live))
        assertNull(state.copy(messageGuard = false).skillAgent(live))
        assertNull(state.copy(sessions = listOf(live.copy(canMessage = false))).skillAgent(live))
        assertNull(state.copy(selected = live.copy(key = key.copy(sessionId = "next"))).skillAgent(live))
        for (unsupported in listOf(item(advertised = false), item(kind = "sub"), item(provider = "claude"))) {
            assertNull(state.copy(sessions = listOf(unsupported), selected = unsupported).skillAgent(unsupported))
        }
    }

    @Test fun namesOnlyHistoryFiltersByCatalogAndRetainsFiveDistinctRecentChoices() {
        var history = SkillHistory().favorite("kept", true).favorite("missing", true).favorite("removed", true).favorite("removed", false)
        for (name in listOf("oldest", "one", "two", "three", "four", "five", "two")) history = history.selected(name)
        val loaded = decodeSkillHistory(encodeSkillHistory(history))
        assertEquals(listOf("two", "five", "four", "three", "one"), loaded.recent)
        assertEquals(SkillHistory(setOf("kept"), listOf("two", "four")), loaded.forCatalog(setOf("kept", "two", "four")))
        val byAccount = mapOf(SkillAccount(key) to loaded)
        assertEquals(loaded, byAccount[SkillAccount(key.copy(sessionId = "another"))])
        assertNull(byAccount[SkillAccount(key.copy(origin = "https://other.test"))])
        assertNull(byAccount[SkillAccount(key.copy(account = "other"))])
    }

    @Test fun draftEditPreservesAttachmentsAndSelectionRequiresExplicitSend() = runTest {
        val attachment = Attachment("fixture", "file.txt", "text/plain", 1, true)
        var local = MessageLocalState(MessageDraft("/pedido", attachments = listOf(attachment)))
        val store = object : MessageStore {
            override suspend fun message(key: SessionKey) = local
            override suspend fun updateMessage(key: SessionKey, update: (MessageLocalState) -> MessageLocalState) = update(local).also { local = it }
        }
        val posts = mutableListOf<String>()
        val controller = MessageController({ _, body ->
            posts += assertNotNull(body)
            """{"id":"sent","status":"delivered"}"""
        }, store, this, { _, _ -> true }, {}, {})
        controller.start()
        controller.open(key)
        controller.state.first { !it.loading }
        val before = controller.state.value.draft
        assertEquals("/pedido", before.text)
        assertEquals(listOf(attachment), before.attachments)
        val inserted = assertNotNull(skillDraft(before.text, "team/setup", true))
        controller.edit(text = inserted)
        assertEquals(listOf(attachment), controller.state.value.draft.attachments)
        assertTrue(posts.isEmpty())
        controller.edit(files = emptyList()) // The host fixture is not a real upload.
        controller.send("agent")
        testScheduler.runCurrent()
        assertEquals(inserted, wireJson.parseToJsonElement(posts.single()).jsonObject.getValue("text").jsonPrimitive.content)
        controller.close()
    }
}
