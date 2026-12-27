package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.DIRECTIVE_LINE
import br.com.xlinx.habblaud.data.TerminalEntry
import br.com.xlinx.habblaud.data.chatFlavour
import org.intellij.markdown.MarkdownElementTypes as Element
import org.intellij.markdown.MarkdownTokenTypes as Token
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMTokenTypes as Gfm
import com.mikepenz.markdown.utils.EntityConverter
import org.intellij.markdown.parser.MarkdownParser

private val sentence = Regex("[.!?…]+(?=\\s|$)|\\n+")

private val silentTag = Regex("""<(svg|script|style|code|pre|template|noscript|head|iframe|canvas|audio|video)\b""", RegexOption.IGNORE_CASE)
private val url = Regex("""(?i)\b(?:https?://|www\.)[^\s<]+""")
private val pendingNumber = Regex("""\s*\d{1,9}\.""")

// O parser pode reclassificar texto já falado quando chega o fechamento de uma marca.
private fun prose(source: String, from: Int, finished: Boolean, positions: IntArray): String = buildString {
    var skipUntil = 0
    fun emit(c: Char, end: Int) {
        if (end <= from) return
        val ch = if (c == '\n') c else if (c.isWhitespace() || c == '\u0000' || c == '|') ' ' else c
        if (ch == ' ' && (isEmpty() || last().isWhitespace())) return
        if (ch == '>' && (isEmpty() || last() == '\n')) return
        positions[length] = end
        append(ch)
    }
    fun visit(node: ASTNode) {
        val start = node.startOffset
        val end = node.endOffset
        if (end <= skipUntil || end <= from) return
        when (node.type) {
            Element.CODE_BLOCK, Element.CODE_FENCE, Element.CODE_SPAN, Element.HTML_BLOCK,
            Element.LINK_DEFINITION, Element.LINK_DESTINATION, Element.LINK_TITLE, Element.IMAGE,
            Element.AUTOLINK, Token.AUTOLINK, Token.EMAIL_AUTOLINK, Gfm.GFM_AUTOLINK,
            Token.HARD_LINE_BREAK, Gfm.TABLE_SEPARATOR -> emit(' ', end)
            Token.ATX_HEADER, Token.SETEXT_1, Token.SETEXT_2, Token.HORIZONTAL_RULE,
            Token.BLOCK_QUOTE, Token.LIST_BULLET, Token.LIST_NUMBER, Gfm.CHECK_BOX,
            Token.EMPH, Gfm.TILDE, Token.RBRACKET, DIRECTIVE_LINE -> Unit
            Token.LBRACKET -> if (!finished && node.parent?.type != Element.LINK_TEXT &&
                node.parent?.type != Element.LINK_LABEL) skipUntil = source.length
            Element.LINK_LABEL -> if (node.parent?.type == Element.SHORT_REFERENCE_LINK) {
                node.children.forEach(::visit)
            }
            Element.INLINE_LINK, Element.FULL_REFERENCE_LINK ->
                node.children.firstOrNull { it.type == Element.LINK_TEXT }?.let(::visit)
            Token.HTML_TAG -> {
                val tag = source.substring(start, end)
                val name = silentTag.matchAt(source, start)?.groupValues?.get(1)
                if (name != null && !tag.endsWith("/>")) {
                    val close = source.indexOf("</$name>", end, ignoreCase = true)
                    skipUntil = if (close < 0) source.length else close + name.length + 3
                    emit(' ', skipUntil)
                } else if (tag.startsWith("<br", ignoreCase = true)) emit('\n', end)
            }
            else -> if (node.children.isNotEmpty()) node.children.forEach(::visit)
            else {
                var i = maxOf(from, skipUntil, start)
                while (i < end) {
                    val c = source[i]
                    if (c == '`' || (c == '!' && source.getOrNull(i + 1) == '[') ||
                        (c == '(' && source.getOrNull(i - 1) == ']') ||
                        (c == '<' && source.getOrNull(i + 1)?.let { it.isLetter() || it in "!/?" } == true)) {
                        skipUntil = source.length
                        return
                    }
                    val link = if (c in "hHwW") url.matchAt(source, i) else null
                    if (link != null) {
                        skipUntil = link.range.last + 1
                        emit(' ', skipUntil)
                        i = skipUntil
                    } else {
                        i++
                        if (c != '*' && c != '~' && (c != '_' || source.getOrNull(i - 2)?.isLetterOrDigit() == true)) {
                            emit(c, i)
                        }
                    }
                }
            }
        }
    }
    visit(MarkdownParser(chatFlavour).buildMarkdownTreeFromString(source))
}

private fun comesAfter(id: String?, earlier: String?): Boolean {
    val time = id?.substringBefore(':')?.toLongOrNull() ?: return false
    val previous = earlier?.substringBefore(':')?.toLongOrNull() ?: return false
    return time > previous || time == previous &&
        (id.substringAfter(':').toIntOrNull() ?: 0) > (earlier.substringAfter(':').toIntOrNull() ?: 0)
}

internal class LiveReply(before: List<TerminalEntry>, private val prompt: String) {
    private val history = before.mapTo(mutableSetOf()) { it.id }
    private val offsets = mutableMapOf<String, Int>()
    private var echo: String? = null

    private var worked = false

    fun noteActivity() { worked = true }

    fun canFinish(entries: List<TerminalEntry>): Boolean {
        val user = promptIndex(entries)
        return user >= 0 && (worked || user < entries.lastIndex)
    }

    private fun promptIndex(entries: List<TerminalEntry>): Int {
        val user = entries.indexOfLast { it.kind == "user" }
        if (user < 0) return -1
        val entry = entries[user]
        if (entry.id in history) return -1
        if (echo == null && entry.text.trim() == prompt) echo = entry.id
        check(entry.id == echo) { "Outra mensagem iniciou um turno." }
        return user
    }

    fun take(
        entries: List<TerminalEntry>, finished: Boolean, partials: Collection<TerminalEntry> = emptyList(),
    ): List<String> = buildList {
        val user = promptIndex(entries)
        if (user < 0) return@buildList
        // Um bloco posterior só pode falar quando o transcript confirmar o anterior.
        val pending = if (finished) null else partials.firstOrNull { p -> entries.none { it.streamId == p.streamId } }
        for (i in user + 1..entries.size) {
            val reply = entries.getOrNull(i) ?: pending ?: break
            if (reply.kind != "assistant" || reply.id in history || reply.text.isBlank()) continue
            if (reply !== pending && pending != null && comesAfter(reply.streamId, pending.streamId)) continue
            val key = reply.streamId ?: reply.id
            val from = offsets[key] ?: 0
            if (from >= reply.text.length) continue
            val complete = reply !== pending && (finished || i < entries.lastIndex || pending != null)
            val positions = IntArray(reply.text.length - from)
            val text = prose(reply.text, from, complete, positions)
            var start = 0
            while (start < text.length) {
                val boundary = sentence.find(text, start)?.range?.last?.plus(1)
                val early = if (!complete && boundary == null && text.length - start > 96)
                    text.lastIndexOf(' ', start + 96) else -1
                var end = when {
                    early >= start + 48 -> early
                    (boundary ?: text.length) - start > 400 -> {
                        val limit = start + 400
                        text.lastIndexOf(' ', limit).takeIf { it > start } ?: limit
                    }
                    boundary != null -> boundary
                    complete -> text.length
                    else -> break
                }
                if (text[end - 1].isHighSurrogate()) end--
                if (end == start) break
                val chunk = EntityConverter.replaceEntities(text.substring(start, end).trim(), true, true)
                    .replace('\u0000', ' ').trim()
                if (!complete && end == text.length &&
                    (pendingNumber.matches(chunk) || chunk == "!" || chunk.endsWith(" !"))) break
                if (chunk.any { it !in ".!?… " }) add(chunk)
                start = end
            }
            if (start > 0) offsets[key] = positions[start - 1]
        }
    }
}
