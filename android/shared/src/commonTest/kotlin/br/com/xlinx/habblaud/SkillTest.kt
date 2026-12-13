package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class SkillTest {
    private val key = SessionKey("https://example.test", "omp", "acct", "current")

    @Test fun completionsKeepExactLinesAndRejectUnsafeOrStaleResults() {
        val response = """{"sessionId":"current","hint":"<nome>","items":[
            {"label":"A","text":"/mcp test  A "},
            {"label":"B","text":"/mcp2 test B"},
            {"label":"C","text":"/mcp test\nC"},
            {"label":"D","text":"/mcp ${"x".repeat(19996)}"},
            {"label":"${"e".repeat(513)}","text":"/mcp test E"}
        ]}"""
        val result = parseCompletions(response, "current", "/mcp test  ")
        assertEquals("<nome>", result.hint)
        assertEquals("/mcp test  A ", result.items.single().completionText)
        assertFailsWith<IllegalArgumentException> { parseCompletions(response, "another", "/mcp test  ") }
        val many = List(101) { """{"label":"$it","text":"/mcp $it"}""" }.joinToString()
        assertFailsWith<IllegalArgumentException> {
            parseCompletions("""{"sessionId":"current","items":[$many]}""", "current", "/mcp ")
        }
    }

    @Test fun commandsPreserveSurroundingTextAndIgnorePaths() {
        val text = "🙂 revise /im  pedido"
        val command = assertNotNull(skillCommand(text, text.indexOf("  ")))
        assertEquals("im", command.query)
        val draft = decodeSkillDraft("Use skill://one\n$text")
        val next = assertNotNull(draft.choose(command, "agência/revisão-final"))
        assertEquals("Use skill://one\nUse skill://agência/revisão-final\n🙂 revise   pedido", next.encode())
        assertEquals(next, decodeSkillDraft(next.encode()))
        assertEquals(listOf("one"), draft.choose(command, "one")?.names)
        for (literal in listOf("http://example.org", "/tmp/arq", "//host", "a/b", "/im ", "branch:/x"))
            assertNull(skillCommand(literal, literal.length))
        assertNull(skillCommand("/tmp/arq", 4))
        assertEquals("Use skill://../bad\npedido", decodeSkillDraft("Use skill://../bad\npedido").body)
    }

    @Test fun slashOrdersFavoritesThenRecentWithoutDuplicates() {
        val skills = listOf(Skill("one", "Redação"), Skill("two"), Skill("three"))
        val history = SkillHistory(setOf("three"), listOf("two", "three"))
        assertEquals(listOf("three", "two", "one"), skills.suggestions("", history).map { it.name })
        assertEquals(listOf(skills.first()), skills.suggestions("DAÇÃO", history))
    }

    @Test fun referenceCountsTowardTheSameLimitWithoutTruncatingTheDraft() {
        val text = "🙂".repeat((MESSAGE_TEXT_LIMIT - "Use skill://x\n".length) / 2)
        val command = assertNotNull(skillCommand("/ $text", 1))
        val draft = decodeSkillDraft("/ " + text.drop(2) + "a")
        assertEquals(MESSAGE_TEXT_LIMIT, assertNotNull(draft.choose(command, "x")).encode().length)
        assertNull(draft.choose(command, "xx"))
    }

    @Test fun commandsAreDistinctFromSkillsAndRunOnlyOnExactLeadingNames() {
        val catalog = parseSkills("""{"sessionId":"current","skills":[{"name":"review"}],"commands":[{"name":"review"},{"name":"ext/run"},{"name":"?"}]}""", "current")
        val history = SkillHistory(favorites = setOf("review"))
        assertEquals(listOf("skill:review", "command:review"), catalog.suggestions("review", history).map { it.tag })
        assertEquals(listOf(Skill("review")), catalog.suggestions("", history, includeCommands = false))
        assertEquals(Skill("review"), catalog.suggestions("", history).first())
        for (body in listOf("/ext/run abc", "/review", "/? ")) assertTrue(catalog.hasCommand(slashName(body)))
        for (body in listOf(" /review", "use /review", "/Review", "/rev", "/review/file", "/tmp/a", "//review"))
            assertFalse(catalog.hasCommand(slashName(body)))
        assertFalse(parseSkills("""{"sessionId":"current","skills":[{"name":"review"}]}""", "current").hasCommand("review"))
        assertFailsWith<IllegalArgumentException> {
            parseSkills("""{"sessionId":"current","skills":[],"commands":[{"name":"bad/../name"}]}""", "current")
        }
    }

    @Test fun choosingOnlyCompletesACommandAndPreservesArguments() {
        val token = SkillCommand(0, "re")
        val draft = decodeSkillDraft("/re")
        assertEquals("/review ", draft.insertCommand(token, "review")?.encode())
        assertEquals("/review a b", draft.copy(body = "/re a b").insertCommand(token, "review")?.encode())
        assertNull(draft.copy(names = listOf("chip")).insertCommand(token, "review"))
        assertNull(draft.insertCommand(token.copy(start = 1), "review"))
        val limit = "/x " + "a".repeat(MESSAGE_TEXT_LIMIT - 5) + "🙂"
        assertTrue(validSlash(limit))
        assertFalse(validSlash(limit + "a"))
        for (bad in listOf("\n", "\r", "\t", "\u0000", "\u0085", "\u2028", "\u2029", "\u200B"))
            assertFalse(validSlash("/review ${bad}arg"))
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
        val local = mutableMapOf(key to MessageLocalState(MessageDraft("pedido /set", attachments = listOf(attachment))))
        val store = object : MessageStore {
            override suspend fun message(key: SessionKey) = local[key] ?: MessageLocalState()
            override suspend fun updateMessage(key: SessionKey, update: (MessageLocalState) -> MessageLocalState) =
                update(message(key)).also { local[key] = it }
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
        assertEquals("pedido /set", before.text)
        assertEquals(listOf(attachment), before.attachments)
        val inserted = assertNotNull(decodeSkillDraft(before.text).choose(
            assertNotNull(skillCommand(before.text, before.text.length)), "team/setup")).encode()
        assertEquals("Use skill://team/setup\npedido ", inserted)
        controller.edit(text = inserted)
        controller.open(key.copy(sessionId = "other"))
        assertEquals("", controller.state.first { !it.loading }.draft.text)
        controller.open(key)
        val restored = controller.state.first { !it.loading }.draft
        assertEquals(SkillDraft(listOf("team/setup"), "pedido "), decodeSkillDraft(restored.text))
        assertEquals(listOf(attachment), controller.state.value.draft.attachments)
        assertTrue(posts.isEmpty())
        controller.edit(files = emptyList()) // The host fixture is not a real upload.
        controller.send("agent")
        testScheduler.runCurrent()
        assertEquals(inserted, wireJson.parseToJsonElement(posts.single()).jsonObject.getValue("text").jsonPrimitive.content)
        controller.close()
    }
}
