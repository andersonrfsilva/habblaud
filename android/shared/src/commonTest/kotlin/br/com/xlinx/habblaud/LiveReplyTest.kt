package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.TerminalEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveReplyTest {
    private val prompt = TerminalEntry("u", "user", "Oi")
    private val answer = TerminalEntry("a", "assistant", "Tudo bem? Ainda")

    @Test fun waitsForNewPromptThenReadsOnlyNewSentences() {
        val old = listOf(prompt.copy(id = "old"), answer.copy(id = "old-a"))
        val reply = LiveReply(old, prompt.text)
        assertTrue(reply.take(old, true).isEmpty())
        assertFalse(reply.answered)
        val current = old + prompt + answer
        assertEquals(listOf("Tudo bem?"), reply.take(current, false))
        assertTrue(reply.take(current, false).isEmpty())
        val final = old + prompt + answer.copy(text = "Tudo bem? Ainda aqui. Fim")
        assertEquals(listOf("Ainda aqui."), reply.take(final, false))
        assertEquals(listOf("Fim"), reply.take(final, true))
        assertTrue(reply.take(final, true).isEmpty())
        assertFailsWith<IllegalStateException> { reply.take(final + prompt.copy(id = "other"), true) }
    }

    @Test fun excludesToolsStatusAndMarkdownCode() {
        val entries = listOf(prompt, TerminalEntry("t", "tool", "pwd"), TerminalEntry("s", "system", "ok"),
            answer.copy(text = "Antes.\n\n```kt\nprintln(1)\n```\n\n`abc` Depois!"))
        assertEquals(listOf("Antes.", "Depois!"), LiveReply(emptyList(), prompt.text).take(entries, true))
    }

    @Test fun longWordsDoNotSplitSurrogatePairs() {
        val text = "x".repeat(399) + "\uD83D\uDE00" + "y".repeat(430)
        val chunks = LiveReply(emptyList(), prompt.text).take(listOf(prompt, answer.copy(text = text)), true)
        assertTrue(chunks.all { it.length <= 400 && !it.last().isHighSurrogate() })
        assertEquals(text, chunks.joinToString(""))
    }
}
