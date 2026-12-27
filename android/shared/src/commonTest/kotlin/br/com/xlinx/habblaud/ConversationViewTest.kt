package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.TerminalEntry
import br.com.xlinx.habblaud.data.wireJson
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class ConversationViewTest {
    private val entries = listOf("user", "thinking", "tool", "result", "assistant", "system").map { TerminalEntry(it, it, it) }
    private fun kinds(view: String) = visibleEntries(entries, view).map { it.kind }

    @Test fun promptsShowsOnlyYourMessagesAndAgentReplies() = assertEquals(listOf("user", "assistant"), kinds("prompts"))
    @Test fun noToolsKeepsThinkingAndSystem() = assertEquals(listOf("user", "thinking", "assistant", "system"), kinds("no_tools"))
    @Test fun allShowsEverything() = assertEquals(entries.map { it.kind }, kinds("all"))

    @Test fun advisorCommentsParseAndStayInTheirOwnTurnGroupOutsidePrompts() {
        val first = assertNotNull(TerminalEntry.parse(wireJson.parseToJsonElement(
            """{"id":"advisor-1","kind":"advisor","text":"Primeiro comentário","at":7}""",
        ).jsonObject))
        assertEquals(TerminalEntry("advisor-1", "advisor", "Primeiro comentário", at = 7), first)

        val input = TerminalEntry("user", "user", "Pedido")
        val thought = TerminalEntry("thought", "thinking", "Pensamento do agente")
        val tool = TerminalEntry("tool", "tool", "pwd")
        val second = first.copy(id = "advisor-2", text = "Segundo comentário", at = 9)
        val reply = TerminalEntry("reply", "assistant", "Resposta do agente")
        val nextInput = input.copy(id = "user-2")
        val nextAdvisor = first.copy(id = "advisor-3", text = "Outro turno")
        val transcript = listOf(input, first, thought, tool, second, reply, nextInput, nextAdvisor)
        val advisorGroup = EntryRow(first.copy(text = "Primeiro comentário\n\n---\n\nSegundo comentário", at = 9), count = 2)

        val rows = groupTurn(visibleEntries(transcript, "all"))
        assertEquals(listOf(EntryRow(input), advisorGroup, EntryRow(thought), EntryRow(tool, tools = listOf(tool)),
            EntryRow(reply), EntryRow(nextInput), EntryRow(nextAdvisor)), rows)
        assertEquals(rows.filterNot { it.entry.kind == "tool" }, groupTurn(visibleEntries(transcript, "no_tools")))
        assertEquals(listOf(input, reply, nextInput), visibleEntries(transcript, "prompts"))
    }

    @Test fun thinkingAndToolsOfATurnBecomeOneCountedRowEach() {
        val rows = groupTurn(listOf(
            TerminalEntry("t1", "thinking", "um"), TerminalEntry("x", "tool", "ls"), TerminalEntry("rx", "result", "a.txt", toolUseId = "x"),
            TerminalEntry("t2", "thinking", ""), TerminalEntry("y", "tool", "cat", at = 9), TerminalEntry("ry", "result", "conteúdo", toolUseId = "y"),
            TerminalEntry("t3", "thinking", "três"), TerminalEntry("a", "assistant", "ok"), TerminalEntry("ro", "result", "sem ferramenta", toolUseId = "fora"),
            TerminalEntry("u", "user", "próximo"), TerminalEntry("t4", "thinking", "quatro"), TerminalEntry("z", "tool", "pwd"),
        ))
        // O resultado de uma ferramenta da lista não vira linha (fica no grupo); o de uma ferramenta fora da lista fica.
        assertEquals(listOf("t1" to 3, "x" to 2, "a" to 1, "ro" to 1, "u" to 1, "t4" to 1, "z" to 1), rows.map { it.entry.id to it.count })
        assertEquals("um\n\n---\n\ntrês", rows[0].entry.text)
        // O grupo das ferramentas fica no lugar da primeira, leva a hora da última e lista todas, na ordem.
        assertEquals(listOf("x", "y"), rows[1].tools.map { it.id })
        assertEquals(9L, rows[1].entry.at)
        assertEquals(listOf("z"), rows[6].tools.map { it.id })
    }

    @Test fun threeThoughtsDiscardBlankMiddleText() {
        val first = TerminalEntry("t1", "thinking", "um", at = 1)
        assertEquals(listOf(EntryRow(first.copy(text = "um\n\n---\n\ntrês", at = 3), count = 3)), groupTurn(listOf(
            first, TerminalEntry("t2", "thinking", " \n\t", at = 2),
            TerminalEntry("t3", "thinking", "três", at = 3),
        )))
    }

    @Test fun interleavedThoughtsAndToolsKeepFirstPositionsAndMetadata() {
        val first = TerminalEntry("t1", "thinking", "um", at = 1)
        val tool = TerminalEntry("x", "tool", "ls", at = 2)
        val nextTool = TerminalEntry("y", "tool", "cat", at = 4)
        val answer = TerminalEntry("a", "assistant", "ok")
        assertEquals(listOf(
            EntryRow(first.copy(text = "um\n\n---\n\ndois", at = 3), count = 2),
            EntryRow(tool.copy(at = 4), count = 2, tools = listOf(tool, nextTool)),
            EntryRow(answer),
        ), groupTurn(listOf(
            first, tool, TerminalEntry("t2", "thinking", "dois", at = 3),
            answer, nextTool, TerminalEntry("rx", "result", "arquivo", toolUseId = "x"),
        )))
    }

    @Test fun emptyFirstThoughtAddsNoLeadingSeparator() {
        for (blank in listOf("", " \n\t")) {
            val first = TerminalEntry("t1", "thinking", blank)
            assertEquals(listOf(EntryRow(first.copy(text = "dois\n\n---\n\ntrês"), count = 3)), groupTurn(listOf(
                first, TerminalEntry("t2", "thinking", "dois"), TerminalEntry("t3", "thinking", "três"),
            )))
        }
    }

    @Test fun blankThoughtStaysUnchangedUntilAnotherThoughtJoins() {
        val first = TerminalEntry("t1", "thinking", " \n\t")
        assertEquals(listOf(EntryRow(first)), groupTurn(listOf(first)))
        assertEquals(listOf(EntryRow(first.copy(text = ""), count = 2)), groupTurn(listOf(
            first, TerminalEntry("t2", "thinking", " "),
        )))
    }

    @Test fun nullTimestampsKeepLastNonNullTimestampInEachGroup() {
        val first = TerminalEntry("t1", "thinking", "um")
        val tool = TerminalEntry("x", "tool", "ls")
        val nextTool = TerminalEntry("y", "tool", "cat", at = 8)
        val lastTool = TerminalEntry("z", "tool", "pwd")
        assertEquals(listOf(
            EntryRow(first.copy(text = "um\n\n---\n\ndois\n\n---\n\ntrês", at = 7), count = 3),
            EntryRow(tool.copy(at = 8), count = 3, tools = listOf(tool, nextTool, lastTool)),
        ), groupTurn(listOf(
            first, tool, TerminalEntry("t2", "thinking", "dois", at = 7),
            nextTool, TerminalEntry("t3", "thinking", "três"), lastTool,
        )))
    }

    @Test fun userStartsIndependentThoughtAndToolGroups() {
        val first = TerminalEntry("t1", "thinking", "um", at = 1)
        val tool = TerminalEntry("x", "tool", "ls", at = 2)
        val user = TerminalEntry("u", "user", "próximo")
        val next = TerminalEntry("t3", "thinking", "", at = 5)
        val nextTool = TerminalEntry("z", "tool", "pwd", at = 6)
        assertEquals(listOf(
            EntryRow(first.copy(text = "um\n\n---\n\ndois", at = 3), count = 2),
            EntryRow(tool, tools = listOf(tool)),
            EntryRow(user),
            EntryRow(next.copy(text = "quatro"), count = 2),
            EntryRow(nextTool, count = 2, tools = listOf(nextTool, TerminalEntry("w", "tool", "date"))),
        ), groupTurn(listOf(
            first, tool, TerminalEntry("t2", "thinking", "dois", at = 3), user,
            next, nextTool, TerminalEntry("t4", "thinking", "quatro"), TerminalEntry("w", "tool", "date"),
        )))
    }

    @Test fun responseErrorIsRecoveredOnlyWhenTheAgentContinuesInTheSameTurn() {
        // 12:14: resposta cortada (texto já veio) → erro → continuação; depois um erro final sem continuação antes da sua mensagem.
        val recovered = recoveredErrors(listOf(
            TerminalEntry("u1", "user", "eae"), TerminalEntry("a1:t0", "assistant", "Ainda há três"), TerminalEntry("a1:err", "system", "Erro: socket"),
            TerminalEntry("a2:t0", "assistant", "mais campos"), TerminalEntry("a3:err", "system", "Erro: socket"), TerminalEntry("a4:k0", "thinking", ""),
            TerminalEntry("a5:err", "system", "Erro: limite"), TerminalEntry("u2", "user", "sim"), TerminalEntry("x:int", "system", "Interrompido"),
        ))
        assertEquals(setOf("a1:err", "a3:err"), recovered)
    }

    @Test fun embeddedImageExcludesEvenLongRepliesFromSummaries() {
        val reply = TerminalEntry("a", "assistant", "Texto comum. ".repeat(50))
        assertTrue(canSummarizeReply(reply))
        assertFalse(canSummarizeReply(reply.copy(text = reply.text + "\n![Gráfico](DaTa:ImAgE/png;base64,AAAA)")))
    }

    @Test fun briefStartsAtFirstProseSkipsCodeTitlesTablesAndCutsAtWord() {
        val reply = "## Causa\n\n```kotlin\nval x = 1\n```\n\nO **resumo** demora: `slot` atende 2 por vez.\n\n| a | b |\n|---|---|\n\n- Cada pedido leva 2,3 s.\n- A fila cresce.\n\n" + "fim ".repeat(200)
        val brief = replyBrief(reply)
        assertEquals("O resumo demora: slot atende 2 por vez. Cada pedido leva 2,3 s. A fila cresce.", brief.substringBefore(" fim"))
        assertTrue(brief.length <= 400 && brief.endsWith("fim…"), brief)
        assertEquals("", replyBrief("```\n" + "código\n".repeat(100) + "```"))
    }
}
