package br.com.xlinx.habblaud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NotesTest {
    @Test fun splitsAtWhitespaceAndSkipsBlankChunks() {
        val paragraph = "frase ".repeat(24).trimEnd()
        val text = "$paragraph\n${" ".repeat(400)}$paragraph"
        assertEquals(listOf(paragraph, paragraph), noteSpeechChunks(text).toList())
    }

    @Test fun doesNotLoseTextOrSeparateEmojiAtTheLimit() {
        val prefix = "a".repeat(179)
        val suffix = "😀" + "b".repeat(175)
        val text = prefix + suffix
        val chunks = noteSpeechChunks(text).toList()
        assertEquals(listOf(prefix, suffix), chunks)
        assertTrue(chunks.all { it.length <= 400 })
    }

    @Test fun countsIntactSpeechAfterTypedEdits() {
        val draft = NoteDraft()
        draft.edit("Oi")
        draft.append("Uma frase ditada")
        assertEquals("Oi Uma frase ditada", draft.text)
        assertTrue(draft.mainlySpoken())
        draft.edit("Uma frase ditada")
        assertTrue(draft.mainlySpoken())
        draft.edit("Uma frase escrita inteiramente no teclado")
        assertFalse(draft.mainlySpoken())
    }
}
