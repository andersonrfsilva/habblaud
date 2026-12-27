package br.com.xlinx.habblaud.data

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.flavours.commonmark.CommonMarkMarkerProcessor
import org.intellij.markdown.flavours.gfm.GFMConstraints
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.flavours.gfm.table.GitHubTableMarkerProvider
import org.intellij.markdown.parser.LookaheadText
import org.intellij.markdown.parser.MarkerProcessor
import org.intellij.markdown.parser.MarkerProcessorFactory
import org.intellij.markdown.parser.ProductionHolder
import org.intellij.markdown.parser.constraints.MarkdownConstraints
import org.intellij.markdown.parser.constraints.getCharsEaten
import org.intellij.markdown.parser.markerblocks.MarkerBlock
import org.intellij.markdown.parser.markerblocks.MarkerBlockImpl
import org.intellij.markdown.parser.markerblocks.MarkerBlockProvider
import org.intellij.markdown.parser.sequentialparsers.SequentialParser

/** Blocos ricos do omp (`:::nome Título` … `:::`); a gramática segue `packages/tui/src/text/markdown/directives.ts` de lá. */
internal enum class DirectiveKind {
    NOTE, TIP, IMPORTANT, WARNING, CAUTION, INSIGHT, DETAILS,
    /** Abas, colunas e cartões: o grupo só agrupa, cada membro é um painel. */
    GROUP, PANEL,
    /** Etapas, números e árvore: uma lista com título. */
    LIST,
}

private val kinds = mapOf(
    "note" to DirectiveKind.NOTE, "info" to DirectiveKind.NOTE,
    "tip" to DirectiveKind.TIP, "hint" to DirectiveKind.TIP,
    "important" to DirectiveKind.IMPORTANT,
    "warning" to DirectiveKind.WARNING, "warn" to DirectiveKind.WARNING,
    "caution" to DirectiveKind.CAUTION, "danger" to DirectiveKind.CAUTION, "error" to DirectiveKind.CAUTION,
    "insight" to DirectiveKind.INSIGHT,
    "details" to DirectiveKind.DETAILS, "fold" to DirectiveKind.DETAILS,
    "tabs" to DirectiveKind.GROUP, "columns" to DirectiveKind.GROUP, "cards" to DirectiveKind.GROUP, "grid" to DirectiveKind.GROUP,
    "tab" to DirectiveKind.PANEL, "column" to DirectiveKind.PANEL, "card" to DirectiveKind.PANEL,
    "steps" to DirectiveKind.LIST, "timeline" to DirectiveKind.LIST,
    "stats" to DirectiveKind.LIST, "metrics" to DirectiveKind.LIST, "tree" to DirectiveKind.LIST,
)

/** Blocos aninhados além disto ficam como texto: cada nível é uma recursão no parser e na tela. */
private const val MAX_DEPTH = 8

private val opener = Regex("""^ {0,3}(:{3,})[ \t]*([A-Za-z][A-Za-z0-9-]*)(?=[ \t\[]|$)[ \t]*(.*)$""")
private val closer = Regex("""^ {0,3}(:{3,})[ \t]*$""")
private val fenceOpener = Regex("""^ {0,3}(?:(`{3,})[^`]*|(~{3,}).*)$""")
private val fenceCloser = Regex("""^ {0,3}(`{3,}|~{3,})[ \t]*$""")

/** Linha de abertura: tipo e intervalo do título (sem os colchetes de `:::note[Título]`). Nula se o nome não é do omp. */
private class Opening(val colons: Int, val kind: DirectiveKind?, val title: IntRange)

private fun openingAt(line: String): Opening? {
    val match = opener.matchEntire(line) ?: return null
    val text = match.groupValues[3].trimEnd()
    var start = line.length - match.groupValues[3].length
    var end = start + text.length
    if (text.length > 1 && text.startsWith('[') && text.endsWith(']')) { start++; end-- }
    while (start < end && line[start].isWhitespace()) start++
    while (end > start && line[end - 1].isWhitespace()) end--
    return Opening(match.groupValues[1].length, kinds[match.groupValues[2].lowercase()], start until end)
}

/** Texto da linha sem a marca do bloco (vazio no fechamento), para prévias; a própria linha se não for marca. */
internal fun withoutDirectiveMark(line: String): String {
    if (!line.trimStart().startsWith(":::")) return line
    if (closer.matches(line)) return ""
    val opening = openingAt(line)?.takeIf { it.kind != null } ?: return line
    return line.substring(opening.title)
}

internal class Directive(val kind: DirectiveKind, val start: Int, val lineEnd: Int, val title: IntRange) {
    /** Início da linha de fechamento; sem ela (resposta ainda sendo escrita), o bloco vai até o fim. */
    var closeStart = Int.MAX_VALUE
}

/** Uma passada: um fechamento encerra o bloco mais interno com o mesmo número de `:`, senão o mais interno com menos. */
internal fun findDirectives(source: CharSequence): List<Directive> {
    if (":::" !in source) return emptyList()
    class Open(val colons: Int, val directive: Directive?)
    val found = mutableListOf<Directive>()
    val open = mutableListOf<Open>()
    var fence: String? = null
    var start = 0
    while (start <= source.length) {
        val end = source.indexOf('\n', start).let { if (it < 0) source.length else it }
        val line = source.substring(start, end).removeSuffix("\r")
        val lead = line.trimStart().firstOrNull()
        val current = fence
        if (current != null) {
            val mark = fenceCloser.matchEntire(line)?.groupValues?.get(1)
            if (mark != null && mark[0] == current[0] && mark.length >= current.length) fence = null
        } else if (lead == '`' || lead == '~') {
            fence = fenceOpener.matchEntire(line)?.groupValues?.let { it[1] + it[2] }
        } else if (lead == ':') {
            val colons = closer.matchEntire(line)?.groupValues?.get(1)?.length
            if (colons != null) {
                val at = open.indexOfLast { it.colons == colons }.let { same -> if (same >= 0) same else open.indexOfLast { it.colons < colons } }
                if (at >= 0) {
                    while (open.size > at) open.removeAt(open.lastIndex).directive?.closeStart = start
                }
            } else openingAt(line)?.let { opening ->
                val directive = opening.kind?.takeIf { open.count { it.directive != null } < MAX_DEPTH }?.let {
                    Directive(it, start, end, opening.title.first + start..opening.title.last + start)
                }
                if (directive != null) found += directive
                open += Open(opening.colons, directive)
            }
        }
        start = end + 1
    }
    return found
}

internal class DirectiveElementType(val kind: DirectiveKind) : MarkdownElementType("ZAPLAUD_DIRECTIVE_$kind")
private val elementTypes = DirectiveKind.entries.associateWith(::DirectiveElementType)

/** As linhas `:::`, que não aparecem na tela. O título do bloco é um PARAGRAPH dentro da linha de abertura. */
internal val DIRECTIVE_LINE: IElementType = MarkdownElementType("ZAPLAUD_DIRECTIVE_LINE")

/** GFM com os blocos `:::` do omp na mesma árvore: o conteúdo mantém os deslocamentos do texto, de que a busca depende. */
internal val chatFlavour = object : GFMFlavourDescriptor() {
    override val markerProcessorFactory = object : MarkerProcessorFactory {
        override fun createMarkerProcessor(productionHolder: ProductionHolder): MarkerProcessor<*> =
            DirectiveMarkerProcessor(productionHolder)
    }
}

/** `GFMMarkerProcessor` é final: aqui estão as mesmas tabelas e caixas de marcar dele, mais os blocos `:::`. */
private class DirectiveMarkerProcessor(holder: ProductionHolder) : CommonMarkMarkerProcessor(holder, GFMConstraints.BASE) {
    private val providers = listOf(DirectiveProvider()) + super.getMarkerBlockProviders() + GitHubTableMarkerProvider()

    override fun getMarkerBlockProviders(): List<MarkerBlockProvider<StateInfo>> = providers

    override fun populateConstraintsTokens(pos: LookaheadText.Position, constraints: MarkdownConstraints, productionHolder: ProductionHolder) {
        val box = if (constraints is GFMConstraints && constraints.hasCheckbox()) pos.currentLine.indexOf('[', pos.offsetInCurrentLine) else -1
        if (box < 0) return super.populateConstraintsTokens(pos, constraints, productionHolder)
        val type = when (constraints.types.lastOrNull()) {
            '>' -> MarkdownTokenTypes.BLOCK_QUOTE
            '.', ')' -> MarkdownTokenTypes.LIST_NUMBER
            else -> MarkdownTokenTypes.LIST_BULLET
        }
        val line = pos.offset - pos.offsetInCurrentLine
        val end = minOf(line + constraints.getCharsEaten(pos.currentLine), pos.nextLineOrEofOffset)
        productionHolder.addProduction(listOf(
            SequentialParser.Node(pos.offset..line + box, type),
            SequentialParser.Node(line + box..end, GFMTokenTypes.CHECK_BOX),
        ))
    }
}

private class DirectiveProvider : MarkerBlockProvider<MarkerProcessor.StateInfo> {
    // O texto só chega com a primeira posição; o processador vive por uma análise.
    private var directives: List<Directive>? = null
    private var opens: Map<Int, Directive> = emptyMap()
    private var closes: Set<Int> = emptySet()

    private fun lineStart(pos: LookaheadText.Position): Int {
        if (directives == null) directives = findDirectives(pos.originalText).also { found ->
            opens = found.associateBy { it.start }
            closes = found.mapTo(HashSet()) { it.closeStart }
        }
        return pos.offset - pos.offsetInCurrentLine
    }

    override fun createMarkerBlocks(pos: LookaheadText.Position, productionHolder: ProductionHolder, stateInfo: MarkerProcessor.StateInfo): List<MarkerBlock> {
        val start = lineStart(pos)
        // Dentro de lista ou citação a marca continua texto.
        if (stateInfo.currentConstraints.types.isNotEmpty()) return emptyList()
        opens[start]?.let { return listOf(DirectiveBlock(it, stateInfo.currentConstraints, productionHolder)) }
        if (start in closes) return listOf(DirectiveLineBlock(stateInfo.currentConstraints, productionHolder.mark()))
        return emptyList()
    }

    override fun interruptsParagraph(pos: LookaheadText.Position, constraints: MarkdownConstraints): Boolean {
        val start = lineStart(pos)
        return constraints.types.isEmpty() && (start in opens || start in closes)
    }
}

private class DirectiveBlock(private val directive: Directive, constraints: MarkdownConstraints, holder: ProductionHolder) :
    MarkerBlockImpl(constraints, holder.mark()) {
    init {
        val title = directive.title
        val titleEnd = title.last + 1
        holder.addProduction(if (title.isEmpty()) listOf(SequentialParser.Node(directive.start..directive.lineEnd, DIRECTIVE_LINE)) else buildList {
            add(SequentialParser.Node(directive.start..title.first, DIRECTIVE_LINE))
            add(SequentialParser.Node(title.first..titleEnd, MarkdownElementTypes.PARAGRAPH))
            // O `]` de `:::note[Título]` e os espaços do fim.
            if (titleEnd < directive.lineEnd) add(SequentialParser.Node(titleEnd..directive.lineEnd, DIRECTIVE_LINE))
        })
    }

    override fun allowsSubBlocks() = true
    override fun isInterestingOffset(pos: LookaheadText.Position) = pos.offsetInCurrentLine == -1
    override fun calcNextInterestingOffset(pos: LookaheadText.Position) = pos.nextLineOrEofOffset
    override fun getDefaultAction() = MarkerBlock.ClosingAction.DONE
    override fun getDefaultNodeType(): IElementType = elementTypes.getValue(directive.kind)
    // No fim da linha anterior ao fechamento, encerra também a lista, a tabela ou o parágrafo ainda abertos no conteúdo.
    override fun doProcessToken(pos: LookaheadText.Position, currentConstraints: MarkdownConstraints) =
        if (pos.offset + 1 >= directive.closeStart) MarkerBlock.ProcessingResult.DEFAULT else MarkerBlock.ProcessingResult.PASS
}

/** A linha de fechamento: irmã do bloco, sem conteúdo visível. */
private class DirectiveLineBlock(constraints: MarkdownConstraints, marker: ProductionHolder.Marker) : MarkerBlockImpl(constraints, marker) {
    override fun allowsSubBlocks() = false
    override fun isInterestingOffset(pos: LookaheadText.Position) = true
    override fun calcNextInterestingOffset(pos: LookaheadText.Position) = pos.nextLineOrEofOffset
    override fun getDefaultAction() = MarkerBlock.ClosingAction.DONE
    override fun getDefaultNodeType() = DIRECTIVE_LINE
    override fun doProcessToken(pos: LookaheadText.Position, currentConstraints: MarkdownConstraints) =
        if (pos.offsetInCurrentLine == -1) MarkerBlock.ProcessingResult.DEFAULT else MarkerBlock.ProcessingResult.CANCEL
}
