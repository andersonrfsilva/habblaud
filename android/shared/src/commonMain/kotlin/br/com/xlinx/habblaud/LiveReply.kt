package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.TerminalEntry
import org.intellij.markdown.MarkdownElementTypes as Element
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser

private val sentence = Regex("[.!?…]+(?=\\s|$)|\\n+")

private fun prose(source: String): String = buildString {
    fun visit(node: ASTNode) {
        when (node.type) {
            Element.CODE_BLOCK, Element.CODE_FENCE, Element.CODE_SPAN, Element.HTML_BLOCK,
            Element.LINK_DEFINITION, Element.LINK_DESTINATION, Element.IMAGE -> append(' ')
            else -> if (node.children.isEmpty()) append(source, node.startOffset, node.endOffset)
                else node.children.forEach(::visit)
        }
    }
    visit(MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(source))
    // Uma crase ainda sem par pode iniciar código na próxima atualização.
    val open = indexOf('`')
    if (open >= 0) deleteRange(open, length)
}

internal class LiveReply(before: List<TerminalEntry>, private val prompt: String) {
    private val history = before.mapTo(mutableSetOf()) { it.id }
    private val offsets = mutableMapOf<String, Int>()
    private var echo: String? = null
    var answered = false
        private set

    fun take(entries: List<TerminalEntry>, finished: Boolean): List<String> = buildList {
        val user = entries.indexOfLast { it.kind == "user" }
        if (user < 0) return@buildList
        val entry = entries[user]
        if (entry.id in history) return@buildList
        if (echo == null && entry.text.trim() == prompt) echo = entry.id
        check(entry.id == echo) { "Outra mensagem iniciou um turno." }
        for (i in user + 1 until entries.size) {
            val reply = entries[i]
            if (reply.kind != "assistant" || reply.id in history || reply.text.isBlank()) continue
            answered = true
            val text = prose(reply.text)
            var start = offsets[reply.id] ?: 0
            while (start < text.length) {
                val boundary = sentence.find(text, start)?.range?.last?.plus(1)
                var end = when {
                    (boundary ?: text.length) - start > 400 -> {
                        val limit = start + 400
                        text.lastIndexOf(' ', limit).takeIf { it > start } ?: limit
                    }
                    boundary != null -> boundary
                    finished || i < entries.lastIndex -> text.length
                    else -> break
                }
                if (text[end - 1].isHighSurrogate()) end--
                if (end == start) break
                val chunk = text.substring(start, end).trim()
                if (chunk.isNotEmpty()) add(chunk)
                start = end
            }
            offsets[reply.id] = start
        }
    }
}
