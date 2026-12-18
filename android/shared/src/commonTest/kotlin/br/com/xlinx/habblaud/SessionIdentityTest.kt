package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ContextParts
import br.com.xlinx.habblaud.data.SessionStats
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.parseSessionItem
import br.com.xlinx.habblaud.data.parseSessionSummary
import br.com.xlinx.habblaud.data.TaskStatus
import br.com.xlinx.habblaud.data.castOwner
import br.com.xlinx.habblaud.data.SessionItem
import br.com.xlinx.habblaud.data.initKeepsSession
import br.com.xlinx.habblaud.data.snapshotMatchesSession
import br.com.xlinx.habblaud.data.terminalInitMatchesSession
import br.com.xlinx.habblaud.data.liveOrClosed
import br.com.xlinx.habblaud.data.objects
import br.com.xlinx.habblaud.data.wireJson
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class SessionIdentityTest {
    @Test fun projectBindingSeparatesDisplayFromResumeFolder() {
        fun parse(body: String, room: String? = "/display") = assertNotNull(
            parseSessionItem(wireJson.parseToJsonElement(body).jsonObject, "https://example.test", room, 0)
        )
        val prefix = """"provider":"omp","account":"ac","sessionId":"abcde123-1234""""
        val bound = parse("""{$prefix,"cwd":"/cwd","projectBinding":{"state":"bound","root":"/project"}}""")
        assertEquals("/project", bound.project)
        assertEquals("/cwd", bound.resumeProject)
        val recent = parse("""{$prefix,"project":"/cwd","projectBinding":{"state":"bound","root":"/project"}}""", null)
        assertEquals("/project", recent.project)
        assertEquals("/cwd", recent.resumeProject)
        val missing = parse("""{$prefix,"projectBinding":{"state":"pending"}}""")
        assertEquals("/display", missing.project)
        assertNull(missing.resumeProject)
        assertFalse(canResumeCast(missing, "omp"))
        val ambiguous = parse("""{$prefix,"cwd":"/cwd","projectBinding":{"state":"ambiguous"}}""", "/cwd")
        assertEquals("/cwd", ambiguous.project)
        assertEquals("/cwd", ambiguous.resumeProject)
        val legacy = parse("""{$prefix}""")
        assertEquals("/display", legacy.resumeProject)
        val other = parse("""{"provider":"zeroclaw","account":"ac","sessionId":"abcde123-1234","cwd":"/cwd","projectBinding":{"state":"bound","root":"/project"}}""")
        assertEquals("/display", other.project)
        assertEquals("/display", other.resumeProject)
        assertNotEquals(bound.key, bound.key.copy(origin = "https://other.test"))
        assertNotEquals(bound.key, bound.key.copy(account = "other"))
        assertNotEquals(bound.key, bound.key.copy(sessionId = "abcde123-9999"))
    }

    @Test fun sessionParsesCatalogVersionAndLegacyModels() {
        val modern = wireJson.parseToJsonElement("""{"account":"ac","sessionId":"s","modelCatalog":"v1"}""").jsonObject
        val legacy = wireJson.parseToJsonElement("""{"account":"ac","sessionId":"s","models":["openai/gpt"]}""").jsonObject
        assertEquals("v1", assertNotNull(parseSessionItem(modern, "https://example.test", null, 0)).modelCatalog)
        val item = assertNotNull(parseSessionItem(legacy, "https://example.test", null, 0))
        assertNull(item.modelCatalog)
        assertEquals(listOf("openai/gpt"), item.models)
        assertTrue(item.nonZdrModels.isEmpty())
        val inline = wireJson.parseToJsonElement("""{"account":"ac","sessionId":"s","provider":"commandcode","models":["commandcode/a","commandcode/b"],"nonZdrModels":["commandcode/b"]}""").jsonObject
        assertEquals(setOf("commandcode/b"), assertNotNull(parseSessionItem(inline, "https://example.test", null, 0)).nonZdrModels)
    }

    @Test fun closedSummaryDecodesMetadataUsageContextAndTasks() {
        val summary = parseSessionSummary("""
            {
              "title":"Fix query", "project":"/work/app", "firstAt":1000, "lastAt":62000,
              "size":16252928, "model":"gpt", "thinking":"high", "gitBranch":"main",
              "stats":{"toolCalls":5,"tokensIn":1234,"tokensOut":42,"costUSD":0.25,"linesAdded":8,"linesRemoved":2,"subagents":1},
              "context":{"tokens":1024},
              "tasks":[{"id":"t1","title":"Fix query","status":"in_progress","activeForm":"Fixing query","phase":"Code"}]
            }
        """.trimIndent())
        assertEquals("Fix query", summary.title)
        assertEquals("/work/app", summary.project)
        assertEquals(1_000L, summary.firstAt)
        assertEquals(62_000L, summary.lastAt)
        assertEquals(16_252_928L, summary.size)
        assertEquals("gpt", summary.model)
        assertEquals("high", summary.thinking)
        assertEquals("main", summary.gitBranch)
        assertEquals(SessionStats(tokensIn = 1234, tokensOut = 42, costUSD = 0.25, toolCalls = 5, linesAdded = 8, linesRemoved = 2, subagents = 1), summary.stats)
        assertEquals(1_024L, summary.contextTokens)
        assertNull(summary.contextWindow)
        assertEquals(TaskStatus.IN_PROGRESS, summary.tasks.single().status)
        assertEquals("Fixing query", summary.tasks.single().displayTitle)
        assertEquals("Code", summary.tasks.single().phase)
    }

    @Test fun summaryDecodesFinishedSubagentsAndSkipsNameless() {
        val summary = parseSessionSummary("""
            {"size":1,"subagents":[
              {"name":"ArchScout","sessionId":"s1","model":"opus-5-5","lastAt":5000,"context":{"tokens":2048,"window":200000}},
              {"name":"","context":{"tokens":1}},
              {"name":"Semcontexto"}
            ]}
        """.trimIndent())
        assertEquals(
            listOf(
                br.com.xlinx.habblaud.data.SubagentSummary("ArchScout", "s1", "opus-5-5", 5_000L, 2_048L, 200_000L),
                br.com.xlinx.habblaud.data.SubagentSummary("Semcontexto", null, null, null, null, null),
            ),
            summary.subagents,
        )
    }

    @Test fun recentSessionKeepsStartEndAndSizeWithoutSummary() {
        val recent = wireJson.parseToJsonElement("""{"provider":"omp","account":"ac","sessionId":"session","firstAt":1000,"lastAt":1796563200123.75,"size":0}""").jsonObject
        val item = assertNotNull(parseSessionItem(recent, "https://example.test", null, serverTime = 50000))
        assertEquals(1_000L, item.startedAt)
        assertEquals(1_796_563_200_123L, item.lastAt)
        assertEquals(0L, item.transcriptSize)
    }

    @Test fun serializationPreservesSeparatorsAndOrigin() {
        val key = SessionKey("https://example.test:443", "omp", "a:b/\"", "c:d")
        assertEquals(key, SessionKey.deserialize(key.serialize()))
        assertNotEquals(key, key.copy(origin = "http://example.test:443"))
        assertNotEquals(key, key.copy(provider = "claude"))
        assertNotEquals(key, key.copy(account = "a", sessionId = "b:c:d"))
    }
    @Test fun snapshotMustStillBindAgentToOriginalSession() {
        val key = SessionKey("https://example.test", "omp", "account", "old")
        fun snapshot(session: String, provider: String = "omp") =
            """{"agents":[{"id":"agent","kind":"main","account":"account","provider":"$provider","sessionId":"$session"}]}"""
        assertTrue(snapshotMatchesSession(snapshot("old"), key, "agent"))
        assertFalse(snapshotMatchesSession(snapshot("new"), key, "agent"))
        assertFalse(snapshotMatchesSession(snapshot("old", "claude"), key, "agent"))
        assertFalse(snapshotMatchesSession(snapshot("old"), key, "other"))
        assertFalse(snapshotMatchesSession("""{"agents":[]}""", key, "agent"))
    }
    @Test fun terminalInitChecksIdentityAndLeavesLegacyForSnapshot() {
        val key = SessionKey("https://example.test", "omp", "account", "old")
        fun init(agent: String, session: String) = wireJson.parseToJsonElement(
            """{"agentId":"$agent","session":{"account":"account","provider":"omp","sessionId":"$session"}}"""
        ).jsonObject
        assertTrue(terminalInitMatchesSession(init("agent", "old"), key, "agent") == true)
        assertFalse(terminalInitMatchesSession(init("agent", "new"), key, "agent") == true)
        assertFalse(terminalInitMatchesSession(init("other", "old"), key, "agent") == true)
        assertNull(terminalInitMatchesSession(wireJson.parseToJsonElement("""{"agentId":"agent"}""").jsonObject, key, "agent"))
    }
    @Test fun repeatedInitOfTheSameSessionKeepsItButAMovedAgentLeaves() {
        // O /shake reescreve o arquivo e o servidor manda um segundo init da MESMA sessão: a tela continua.
        val key = SessionKey("https://example.test", "omp", "account", "old")
        val item = SessionItem(key, "agent", "t", "/p", "idle", null)
        val sameSession = """{"agents":[{"id":"agent","kind":"main","account":"account","provider":"omp","sessionId":"old"}]}"""
        assertTrue(initKeepsSession(snapshotMatchesSession(sameSession, key, "agent"), listOf(item), item))
        // /clear: o agente foi para outra sessão, no snapshot e na lista.
        val moved = """{"agents":[{"id":"agent","kind":"main","account":"account","provider":"omp","sessionId":"new"}]}"""
        assertFalse(initKeepsSession(snapshotMatchesSession(moved, key, "agent"), listOf(item), item))
        assertFalse(initKeepsSession(true, listOf(item.copy(key = key.copy(sessionId = "new"))), item))
    }
    @Test fun closedOmpSessionBelongsOnlyToTheSingleCastMemberThatLastUsedIt() {
        fun member(id: String, vararg last: Pair<String, String>) = wireJson.parseToJsonElement(
            """{"id":"$id","name":"$id","last":{${last.joinToString(",") { (room, s) -> "\"$room\":\"$s\"" }}}}""").jsonObject
        val key = SessionKey("http://100.64.0.1:4747", "omp", ".omp", "01a1-sessao")
        val didiz = member("didiz", "/a" to "01a1-sessao", "/b" to "01a1-sessao")
        val mira = member("mira", "/a" to "01a1-outra")
        assertEquals("didiz", castOwner(listOf(mira, didiz), key)?.get("id")?.toString()?.trim('"'))
        assertNull(castOwner(listOf(mira), key))
        assertNull(castOwner(listOf(didiz, member("dup", "/c" to "01a1-sessao")), key))
        assertNull(castOwner(listOf(didiz), key.copy(provider = "claude")))
    }
    @Test fun offlineAgentInServerGraceIsAlreadyClosedAndFreesItsContact() {
        val key = SessionKey("https://example.test", "omp", "account", "s")
        val live = SessionItem(key, "agent", "t", "/p", "idle", null, canMessage = true, cast = "didiz")
        assertEquals(live, liveOrClosed(live))
        val closed = liveOrClosed(live.copy(status = "offline"))
        assertNull(closed.agentId)
        assertFalse(closed.canMessage)
        assertEquals("didiz", closed.cast)
    }
    @Test fun onlyWorkingSubagentsAndAdvisorsHangUnderTheirMain() {
        val agents = wireJson.parseToJsonElement("""{"agents":[
            {"id":"m","kind":"main","status":"working"},
            {"id":"m:adv","kind":"sub","parentId":"m","name":"Gandalf","status":"working","role":"__advisor","activity":{"text":"Usando advise"}},
            {"id":"m:a","kind":"sub","parentId":"m","name":"Linus","status":"waiting","role":"A"},
            {"id":"m:b","kind":"sub","parentId":"m","name":"Ada","status":"done","role":"B"},
            {"id":"m:c","kind":"sub","parentId":"m","name":"Bob","status":"idle","role":"C"},
            {"id":"x:d","kind":"sub","parentId":"x","name":"Eva","status":"working"}
        ]}""").jsonObject.objects("agents")
        val subs = br.com.xlinx.habblaud.data.activeSubagents(agents)
        assertEquals(listOf("Gandalf"), subs["m"]?.map { it.name })
        assertEquals(listOf(true), subs["m"]?.map { it.advisor })
        assertEquals("Usando advise", subs["m"]?.first()?.activity)
        assertEquals(listOf("Eva"), subs["x"]?.map { it.name })
    }
    @Test fun mainAgentRecordKeepsUsageAndSessionMetadata() {
        val record = wireJson.parseToJsonElement("""{
            "id":"main","kind":"main","account":"a","sessionId":"s","startedAt":900,"gitBranch":"main",
            "stats":{"tokensIn":1234,"tokensOut":0,"costUSD":1.23,"toolCalls":2,"linesRemoved":3,"subagents":1}
        }""").jsonObject
        val session = assertNotNull(parseSessionItem(record, "https://example.test", null, serverTime = 0))
        assertEquals(SessionStats(tokensIn = 1234, tokensOut = 0, costUSD = 1.23, toolCalls = 2, linesRemoved = 3, subagents = 1), session.stats)
        assertEquals(900L, session.startedAt)
        assertEquals("main", session.gitBranch)
    }

    @Test fun predictionsKeepSnapshotOrderAndOnlyApplyToMainAgents() {
        fun parse(fields: String): SessionItem {
            val record = wireJson.parseToJsonElement("""{"account":"a","sessionId":"s",$fields}""").jsonObject
            return assertNotNull(parseSessionItem(record, "https://example.test", null, serverTime = 0))
        }
        assertEquals(listOf("Most likely", "Another option"), parse(
            """"kind":"main","prediction":["Most likely",42,"Another option",null]""",
        ).predictions)
        assertTrue(parse(""""kind":"main"""").predictions.isEmpty())
        assertTrue(parse(""""kind":"main","prediction":[]""").predictions.isEmpty())
        assertTrue(parse(""""kind":"main","prediction":"not an array"""").predictions.isEmpty())
        assertTrue(parse(""""kind":"main","parentId":"p","prediction":["Child"]""").predictions.isEmpty())
        assertTrue(parse(""""kind":"sub","prediction":["Child"]""").predictions.isEmpty())
    }

    @Test fun mainContextPartsAreOptionalAndMustMatchTokens() {
        fun parse(context: String): SessionItem {
            val record = wireJson.parseToJsonElement("""{"account":"a","sessionId":"s","context":$context}""").jsonObject
            return assertNotNull(parseSessionItem(record, "https://example.test", null, serverTime = 0))
        }
        val parts = """{"system":6,"user":2,"assistant":0,"thinking":1,"tools":3}"""
        assertEquals(ContextParts(6, 2, 0, 1, 3), parse("""{"tokens":12,"window":20,"parts":$parts}""").contextParts)
        val older = parse("""{"tokens":12,"window":20}""")
        assertEquals(12L, older.contextTokens)
        assertEquals(20L, older.contextWindow)
        assertNull(older.contextParts)
        assertNull(parse("""{"tokens":13,"window":20,"parts":$parts}""").contextParts)
    }

    @Test fun subagentDetailsKeepSnapshotMetadataAndRealSessionIdentity() {
        val agents = wireJson.parseToJsonElement("""{"agents":[
            {"id":"child","kind":"sub","parentId":"main","name":"Ada","status":"working","role":"Explore",
             "title":"Find callers","sessionId":"actual-child-session","statusSince":1000,"lastEventAt":2000,
             "model":"provider/child-model","thinking":"high","context":{"tokens":1234,"window":20000,
                 "parts":{"system":1000,"user":100,"assistant":34,"thinking":0,"tools":100}},
             "startedAt":900,"gitBranch":"child","stats":{"tokensIn":1200,"linesAdded":12}},
            {"id":"empty","kind":"sub","parentId":"main","name":"Bob","status":"working"}
        ]}""").jsonObject.objects("agents")
        val subs = br.com.xlinx.habblaud.data.activeSubagents(agents).getValue("main")
        val key = SessionKey("https://example.test", "omp", "account", "parent-session")
        val parent = SessionItem(key, "main", "Parent", "/project", "working", null,
            model = "parent-model", contextTokens = 9999, contextWindow = 10000, contextParts = ContextParts(9999, 0, 0, 0, 0),
            stats = SessionStats(tokensIn = 9999), startedAt = 100, gitBranch = "parent")
        val child = br.com.xlinx.habblaud.data.subSession(parent, subs.first())
        assertEquals("Explore", child.role)
        assertEquals("Find callers", child.task)
        assertEquals("provider/child-model", child.model)
        assertEquals("high", child.thinking)
        assertEquals(1234L, child.contextTokens)
        assertEquals(20000L, child.contextWindow)
        assertEquals(ContextParts(1000, 100, 34, 0, 100), child.contextParts)
        assertEquals(1000L, child.statusSince)
        assertEquals(2000L, child.lastAt)
        assertEquals(SessionStats(tokensIn = 1200, linesAdded = 12), child.stats)
        assertEquals(900L, child.startedAt)
        assertEquals("child", child.gitBranch)
        assertEquals(key, child.parentKey)
        assertEquals("actual-child-session", child.serverSessionId)
        assertNotEquals(child.key.sessionId, child.serverSessionId)
        val empty = br.com.xlinx.habblaud.data.subSession(parent, subs.last())
        assertNull(empty.model)
        assertNull(empty.contextTokens)
        assertNull(empty.contextParts)
        assertNull(empty.serverSessionId)
        assertNull(empty.stats)
        assertNull(empty.startedAt)
        assertNull(empty.gitBranch)
    }
}
