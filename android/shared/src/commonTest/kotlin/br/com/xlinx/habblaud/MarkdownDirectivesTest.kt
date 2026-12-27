package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.TerminalEntry
import br.com.xlinx.habblaud.data.chatFlavour
import br.com.xlinx.habblaud.data.conversationMatches
import br.com.xlinx.habblaud.data.findMarkdownBlocks
import br.com.xlinx.habblaud.data.withoutDirectiveMark
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownDirectivesTest {
    private val code = "```"

    /** Blocos na ordem do texto: `WARNING(P:Título P:corpo)`; as linhas `:::` e as quebras não contam. */
    private fun shape(source: String): String {
        fun walk(node: ASTNode): String? {
            val name = node.type.name
            val text = source.substring(node.startOffset, node.endOffset)
            return when {
                name == "EOL" || name == "ZAPLAUD_DIRECTIVE_LINE" -> null
                name == "PARAGRAPH" -> "P:" + text.replace('\n', '/')
                name == "MARKDOWN_FILE" || name.startsWith("ZAPLAUD_DIRECTIVE_") ->
                    name.removePrefix("ZAPLAUD_DIRECTIVE_") + node.children.mapNotNull(::walk).joinToString(" ", "(", ")")
                else -> name
            }
        }
        return walk(MarkdownParser(chatFlavour).buildMarkdownTreeFromString(source))!!.removePrefix("MARKDOWN_FILE")
    }

    @Test fun blocosSeparamOConteudoDoTextoEmVolta() {
        assertEquals("(P:antes WARNING(P:Título **x** P:corpo UNORDERED_LIST) P:depois)", shape("antes\n:::warning Título **x**\ncorpo\n- a\n:::\ndepois"))
        assertEquals("(UNORDERED_LIST NOTE(UNORDERED_LIST) UNORDERED_LIST)", shape("- a\n:::note\n- b\n:::\n- c"))
        assertEquals("(DETAILS(P:Lista TABLE) TABLE)", shape(":::details Lista\n| a |\n|---|\n| 1 |\n:::\n| b |\n|---|\n| 2 |"))
        assertEquals("(TIP() NOTE(P:U P:x))", shape(":::tip\n:::\n::: NOTE [U]\nx\n:::"))
    }

    @Test fun fechamentoSegueONumeroDeDoisPontos() {
        assertEquals("(GROUP(PANEL(P:A P:um) PANEL(P:B P:dois)) P:fim)", shape("::::tabs\n:::tab A\num\n:::\n:::tab B\ndois\n:::\n::::\nfim"))
        assertEquals("(NOTE(P:T CODE_FENCE P:x) P:y)", shape(":::note T\n$code\n:::\n$code\nx\n:::\ny"))
        assertEquals("(NOTE(P::::nada z/w/:::) P:y)", shape(":::note\n:::nada z\nw\n:::\n:::\ny"))
    }

    @Test fun respostaAindaSendoEscritaEMarcaDesconhecida() {
        assertEquals("(WARNING())", shape(":::warning"))
        assertEquals("(WARNING(P:T P:ainda escrev))", shape(":::warning T\nainda escrev"))
        assertEquals("(P::::nada x/y)", shape(":::nada x\ny"))
        assertEquals("(CODE_FENCE)", shape("$code\n:::warning T\n:::\n$code"))
        // Milhares de aberturas não podem travar nem estourar a pilha.
        assertTrue(shape(":::tip\n".repeat(5_000)).startsWith("(TIP(TIP("))
    }

    @Test fun markdownSemBlocosTemAMesmaArvoreDoGfm() {
        val source = "# T\n\n- [x] a\n  - [ ] b\n1. [x] c\n\n> q\n> - [ ] z\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n${code}sh\nls\n$code\n\n[a](b) ~~c~~\n"
        fun tree(node: ASTNode): String = "${node.type.name}[${node.startOffset},${node.endOffset}]" + node.children.joinToString("", "(", ")", transform = ::tree)
        assertEquals(tree(MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(source)), tree(MarkdownParser(chatFlavour).buildMarkdownTreeFromString(source)))
    }

    @Test fun buscaVozEPreviaNaoTrazemAMarca() {
        val source = ":::warning Cuidado aqui.\nNão apague.\n:::\nFim."
        val blocks = listOf(findMarkdownBlocks(source))
        assertEquals(1, conversationMatches(blocks, "cuidado").size)
        assertTrue(conversationMatches(blocks, "warning").isEmpty())
        val spoken = LiveReply(emptyList(), "Oi").take(listOf(TerminalEntry("u", "user", "Oi"), TerminalEntry("a", "assistant", source)), true)
        assertEquals(listOf("Cuidado aqui.", "Não apague.", "Fim."), spoken)
        assertEquals("Cuidado aqui. Não apague. Fim.", replyBrief(source))
        assertEquals("", withoutDirectiveMark(":::"))
        assertEquals(":::nada x", withoutDirectiveMark(":::nada x"))
        assertFalse(":::" in replyBrief(":::details\nTexto.\n:::"))
    }
}
