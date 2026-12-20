package br.com.xlinx.habblaud

import io.ktor.http.Url
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkdownParser

/** Mesmo limite do desktop: conteúdo da conversa não pode abrir esquemas de aplicativos ou arquivos locais. */
internal fun isHttpMarkdownLink(uri: String): Boolean {
    if (!uri.startsWith("https://", ignoreCase = true) && !uri.startsWith("http://", ignoreCase = true)) return false
    if ('\\' in uri) return false
    // Ktor completa uma autoridade vazia com localhost; links do transcript precisam declarar o destino.
    val authority = uri.substringAfter("://").takeWhile { it !in "/?#" }
    if ('@' in authority || authority.substringBefore(':').isBlank()) return false
    return runCatching { Url(uri).host.isNotBlank() }.getOrDefault(false)
}

/** Texto de mensagem pronto para o renderizador: tabelas coladas em parágrafo separadas e imagens como links. */
internal fun chatMarkdown(source: String): String = markdownImageLinks(markdownTableBreaks(source))

private val TABLE_DELIMITER = Regex("""^ {0,3}\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$""")
private val FENCE = Regex("""^ {0,3}(`{3,}|~{3,})""")

/**
 * Conserta, fora de blocos de código, as tabelas que o parser do renderizador recusa e mostra como texto corrido:
 * - tabela colada no parágrafo ("**Título**" e logo abaixo "| a | b |"): no GFM ela interrompe o parágrafo, aqui
 *   ganha a linha em branco que o parser exige;
 * - separador com número de colunas diferente do cabeçalho (modelos erram com frequência: 9 títulos e 10 "---"):
 *   o separador é refeito com as colunas do cabeçalho, mantendo o alinhamento das que existiam.
 */
internal fun markdownTableBreaks(source: String): String {
    if ("|" !in source || "-" !in source) return source
    val lines = source.split('\n')
    var fence: String? = null
    var changed = false
    val out = StringBuilder(source.length + 8)
    lines.forEachIndexed { i, line ->
        val marker = FENCE.find(line)?.groupValues?.get(1)
        var text = line
        if (fence == null && marker != null) fence = marker
        else if (fence != null && marker != null && marker[0] == fence!![0] && marker.length >= fence!!.length && line.trim() == marker) fence = null
        // 4 espaços ou tab no início: pode ser bloco de código indentado, que fica intocado.
        else if (fence == null && !line.indentedCode() && lines.getOrNull(i - 1)?.indentedCode() != true) {
            if (i > 0 && '|' in line && lines[i - 1].isNotBlank() && '|' !in lines[i - 1] &&
                lines.getOrNull(i + 1)?.let { '|' in it && TABLE_DELIMITER.matches(it) } == true) {
                out.append('\n')
                changed = true
            }
            val header = lines.getOrNull(i - 1)
            if (header != null && '|' in header && '|' in line && TABLE_DELIMITER.matches(line) && !TABLE_DELIMITER.matches(header)) {
                val columns = tableCells(header).size
                val delimiter = tableCells(line)
                if (delimiter.size != columns) {
                    text = List(columns) { delimiter.getOrNull(it) ?: "---" }.joinToString(" | ", "| ", " |")
                    changed = true
                }
            }
        }
        if (i > 0) out.append('\n')
        out.append(text)
    }
    return if (changed) out.toString() else source
}

private fun String.indentedCode(): Boolean = startsWith('\t') || startsWith("    ") || (startsWith(' ') && trimStart(' ').startsWith('\t'))

/** Células de uma linha de tabela GFM: sem as barras das pontas; só `\|` não divide (no GFM, nem `código` protege). */
private fun tableCells(line: String): List<String> {
    val cells = mutableListOf<String>()
    val cell = StringBuilder()
    val s = line.trim()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length) { cell.append(c).append(s[i + 1]); i += 2; continue }
        if (c == '|') { cells.add(cell.toString().trim()); cell.clear() } else cell.append(c)
        i++
    }
    cells.add(cell.toString().trim())
    if (s.startsWith('|')) cells.removeAt(0)
    if (cells.size > 1 && s.endsWith('|') && !s.endsWith("\\|") && cells.last().isEmpty()) cells.removeAt(cells.size - 1)
    return cells
}

/** Como no desktop, imagens viram links; o AST preserva código, escapes e referências sem buscar conteúdo remoto. */
internal fun markdownImageLinks(source: String): String {
    if ("![" !in source) return source
    val offsets = mutableListOf<Int>()
    fun collect(node: ASTNode) {
        if (node.type == MarkdownElementTypes.IMAGE && source.getOrNull(node.startOffset) == '!') offsets.add(node.startOffset)
        node.children.forEach(::collect)
    }
    collect(MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(source))
    if (offsets.isEmpty()) return source
    return buildString(source.length - offsets.size) {
        var start = 0
        for (offset in offsets) {
            append(source, start, offset)
            start = offset + 1
        }
        append(source, start, source.length)
    }
}

internal enum class ImageKind { DATA, HOST_FILE, REMOTE }

internal fun markdownImageKind(dest: String): ImageKind? = when {
    dest.startsWith("data:image/", ignoreCase = true) &&
        dest.substringBefore(',').endsWith(";base64", ignoreCase = true) && ',' in dest -> ImageKind.DATA
    dest.startsWith("/") && !dest.startsWith("//") -> ImageKind.HOST_FILE
    dest.startsWith("file:///", ignoreCase = true) && !dest.substring(7).startsWith("//") -> ImageKind.HOST_FILE
    isHttpMarkdownLink(dest) -> ImageKind.REMOTE
    else -> null
}

/** Link comum cujo destino termina em extensão de imagem também é desenhado. */
internal fun isImageLink(dest: String): Boolean =
    dest.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase() in setOf("png", "jpg", "jpeg", "gif", "webp", "svg")

/** Caminho no host (lido por /api/files) de um destino HOST_FILE. */
internal fun hostFilePath(dest: String): String = if (dest.startsWith("file:", ignoreCase = true)) dest.substring(7) else dest

internal enum class LinkAction { BROWSER, DOWNLOAD, NONE }

/**
 * Toque num link da conversa: http(s) abre no navegador; arquivo do servidor que não é imagem é baixado pelo fluxo da
 * janela de arquivos (a imagem já aparece desenhada abaixo do texto); o resto não faz nada.
 */
internal fun markdownLinkAction(uri: String): LinkAction {
    val dest = uri.removeSurrounding("<", ">")
    return when {
        isHttpMarkdownLink(uri) -> LinkAction.BROWSER
        markdownImageKind(dest) == ImageKind.HOST_FILE && !isImageLink(dest) -> LinkAction.DOWNLOAD
        else -> LinkAction.NONE
    }
}

// O parser Kotlin não aceita espaço entre < > numa definição, embora aceite em links inline.
// Troca só durante o parse, sem deslocar os nós; o destino sempre vem do texto original.
private val angledDefinition = Regex("""^([ \t>]*\[[^\]\r\n]+\]:[ \t]*(?:\r?\n[ \t]*)?<)([^<>\r\n]*)(>)""", RegexOption.MULTILINE)
private val escapedHtml = Regex("&(?:amp|quot|lt|gt);")
private fun rawDestination(value: String): String =
    escapedHtml.replace(EntityConverter.replaceEntities(value.removeSurrounding("<", ">"), true, true)) { entity ->
        when (entity.value) { "&amp;" -> "&"; "&quot;" -> "\""; "&lt;" -> "<"; else -> ">" }
    }

internal fun markdownImages(source: String): List<Pair<String, String>> {
    val images = mutableListOf<Pair<String, String>>()
    val input = angledDefinition.replace(source) { match ->
        val (_, before, destination, after) = match.groupValues
        before + destination.replace(' ', '_').replace('\t', '_') + after
    }
    val tree = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(input)
    fun text(node: ASTNode): String = source.substring(node.startOffset, node.endOffset)
    fun descendant(node: ASTNode, type: org.intellij.markdown.IElementType): ASTNode? =
        node.children.firstOrNull { it.type == type } ?: node.children.firstNotNullOfOrNull { descendant(it, type) }
    fun labelKey(node: ASTNode): CharSequence = LinkMap.normalizeLabel(text(node).removeSurrounding("[", "]").trim())
    val definitions by lazy {
        val destinations = mutableMapOf<CharSequence, String>()
        fun collectDefinitions(node: ASTNode) {
            if (node.type == MarkdownElementTypes.LINK_DEFINITION) {
                val label = descendant(node, MarkdownElementTypes.LINK_LABEL)
                val dest = descendant(node, MarkdownElementTypes.LINK_DESTINATION)
                if (label != null && dest != null) {
                    val key = labelKey(label)
                    if (key !in destinations) destinations[key] = rawDestination(text(dest))
                }
            } else node.children.forEach(::collectDefinitions)
        }
        collectDefinitions(tree)
        destinations
    }
    fun collect(node: ASTNode) {
        val image = node.type == MarkdownElementTypes.IMAGE
        val reference = when (node.type) {
            MarkdownElementTypes.IMAGE ->
                node.children.firstOrNull { it.type == MarkdownElementTypes.FULL_REFERENCE_LINK || it.type == MarkdownElementTypes.SHORT_REFERENCE_LINK }
            MarkdownElementTypes.FULL_REFERENCE_LINK, MarkdownElementTypes.SHORT_REFERENCE_LINK -> node
            else -> null
        }
        val label = reference?.children?.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }
        val destination = if (label != null) {
            definitions[labelKey(label)]
        } else when (node.type) {
            MarkdownElementTypes.IMAGE, MarkdownElementTypes.INLINE_LINK ->
                descendant(node, MarkdownElementTypes.LINK_DESTINATION) ?: descendant(node, MarkdownElementTypes.AUTOLINK)
            MarkdownElementTypes.AUTOLINK, org.intellij.markdown.flavours.gfm.GFMTokenTypes.GFM_AUTOLINK -> node
            else -> null
        }?.let { text(it).removeSurrounding("<", ">") }
        if (destination != null && (image || isImageLink(destination)) && images.none { it.second == destination }) {
            val alt = descendant(node, MarkdownElementTypes.LINK_TEXT) ?: label
            images.add(alt?.let { text(it).removeSurrounding("[", "]") }.orEmpty() to destination)
        }
        // O link pode envolver uma imagem; a imagem não tem mais nada a procurar.
        if (!image) node.children.forEach(::collect)
    }
    collect(tree)
    return images
}
