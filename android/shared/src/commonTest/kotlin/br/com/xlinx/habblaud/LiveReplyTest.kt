package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.TerminalEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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

    @Test fun speaksBeforePersistenceThenContinuesOnceDespiteLatePreview() {
        val reply = LiveReply(emptyList(), prompt.text)
        val preview = answer.copy(id = "123:1", streamId = "123:1")
        assertTrue(reply.take(emptyList(), false, preview).isEmpty())
        assertEquals(listOf("Tudo bem?"), reply.take(listOf(prompt), false, preview))
        assertFalse(reply.answered)
        val more = preview.copy(text = "Tudo bem? Ainda aqui. Falta")
        assertEquals(listOf("Ainda aqui."), reply.take(listOf(prompt), false, more))
        val final = Json.parseToJsonElement("""{"id":"jsonl:t1","kind":"assistant","text":"Tudo bem? Ainda aqui. Falta pouco","streamId":"123:1"}""")
        val saved = listOf(prompt, requireNotNull(TerminalEntry.parse(final.jsonObject)))
        assertTrue(reply.take(saved, false, preview).isEmpty())
        assertTrue(reply.answered)
        assertEquals(listOf("Falta pouco"), reply.take(saved, true, more))
        assertTrue(reply.take(saved, true, more).isEmpty())
    }

    @Test fun pendingSecondBlockPreventsEarlyFinish() {
        val reply = LiveReply(emptyList(), prompt.text)
        val first = answer.copy(text = "Um", streamId = "100:0")
        val second = answer.copy(id = "100:2", text = "Dois.", streamId = "100:2")
        assertEquals(listOf("Um", "Dois."), reply.take(listOf(prompt, first), false, second))
        assertFalse(reply.answered)
        assertTrue(reply.take(listOf(prompt, first, second.copy(id = "saved:t2")), true, second).isEmpty())
        assertTrue(reply.answered)
    }
    @Test fun startsLongStreamingSentenceBeforePeriodWithoutRepeatingWords() {
        val text = "Enquanto você fala eu já consigo preparar a transcrição da mensagem para que tudo fique pronto antes do envio"
        val reply = LiveReply(emptyList(), prompt.text)
        val first = reply.take(listOf(prompt, answer.copy(text = text)), false)
        assertTrue(first.isNotEmpty() && first.single().length < text.length)
        val last = reply.take(listOf(prompt, answer.copy(text = "$text.")), true)
        assertEquals("$text.", (first + last).joinToString(" "))
    }

    @Test fun excludesToolsStatusAndMarkdownCode() {
        val entries = listOf(prompt, TerminalEntry("t", "tool", "pwd"), TerminalEntry("s", "system", "ok"),
            answer.copy(text = "Antes.\n\n```kt\nprintln(1)\n```\n\n`abc` Depois!"))
        assertEquals(listOf("Antes.", "Depois!"), LiveReply(emptyList(), prompt.text).take(entries, true))
    }

    @Test fun speaksLabelsHeadingsAndCellsWithoutMarkup() {
        val text = """
            ## **Resumo**

            > 1. Leia [o *guia*](https://exemplo.org "destino") e [mais][ref].
            > 2. <b class="x">Tudo</b> &amp; ~~nada~~.

            | Item | Valor |
            | :--- | ---: |
            | Café | 10 |

            [ref]: https://exemplo.org/mais
        """.trimIndent()
        val chunks = LiveReply(emptyList(), prompt.text).take(listOf(prompt, answer.copy(text = text)), true)
        assertEquals("Resumo Leia o guia e mais. Tudo & nada. Item Valor Café 10", chunks.joinToString(" "))
    }

    @Test fun skipsEmbeddedContentAndBareDestinations() {
        val text = """Antes <svg><text>segredo.</text></svg> <script>alert(1)</script> <code>abc</code> ![foto](x.png) <https://exemplo.org> https://exemplo.org depois."""
        assertEquals(listOf("Antes depois."), LiveReply(emptyList(), prompt.text).take(listOf(prompt, answer.copy(text = text)), true))
    }

    @Test fun incompleteMarkupNeverSpeaksHiddenTextOrRepeatsLabels() {
        val reply = LiveReply(emptyList(), prompt.text)
        val text = "Início. **Leia. Aqui** [o guia](https://exemplo.org \"Não falar. Nunca\") " +
            "![Oculto. Foto](foto.svg) <svg><text>Interno. Nunca</text></svg> `Código. Nunca` Fim."
        val spoken = mutableListOf<String>()
        for (end in 1..text.length) {
            spoken += reply.take(listOf(prompt, answer.copy(text = text.take(end))), end == text.length)
        }
        assertEquals("Início. Leia. Aqui o guia Fim.", spoken.joinToString(" "))
    }

    @Test fun longLinkDestinationDoesNotConsumeSpeechLimit() {
        val text = "Veja [aqui](https://exemplo.org/${"x".repeat(900)}) agora."
        assertEquals(listOf("Veja aqui agora."), LiveReply(emptyList(), prompt.text).take(listOf(prompt, answer.copy(text = text)), true))
    }

    @Test fun longWordsDoNotSplitSurrogatePairs() {
        val text = "x".repeat(399) + "\uD83D\uDE00" + "y".repeat(430)
        val chunks = LiveReply(emptyList(), prompt.text).take(listOf(prompt, answer.copy(text = text)), true)
        assertTrue(chunks.all { it.length <= 400 && !it.last().isHighSurrogate() })
        assertEquals(text, chunks.joinToString(""))
    }
}
