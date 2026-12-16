package br.com.xlinx.habblaud

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.LocalMarkdownDimens
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.MarkdownComponent
import com.mikepenz.markdown.compose.elements.MarkdownDivider
import com.mikepenz.markdown.compose.elements.material.MarkdownBasicText
import org.intellij.markdown.MarkdownElementTypes.IMAGE
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes.HEADER
import org.intellij.markdown.flavours.gfm.GFMElementTypes.ROW
import org.intellij.markdown.flavours.gfm.GFMTokenTypes.CELL
import kotlin.math.max
import kotlin.math.min

/** Em tabela que não cabe, a palavra mais longa da coluna (URL, caminho) quebra no meio a partir desta largura. */
private val CELL_MIN_CAP = 120.dp

/**
 * Tabela com largura de coluna pelo conteúdo, como no navegador. A biblioteca dá a toda coluna a mesma largura fixa
 * e, em tela estreita, joga as colunas seguintes para fora da tela, atrás de uma rolagem horizontal sem indicação.
 * Aqui as colunas encolhem quebrando o texto; só rola quando nem a palavra mais longa de cada coluna cabe.
 */
@Composable
internal fun ChatTable(content: String, node: ASTNode, style: TextStyle, cell: @Composable (ASTNode, TextStyle) -> Unit) {
    val rows = remember(node) { node.children.filter { it.type == HEADER || it.type == ROW }.map { row -> row.children.filter { it.type == CELL } } }
    val columns = rows.firstOrNull()?.size ?: 0
    if (columns == 0) return
    val dimens = LocalMarkdownDimens.current
    val padding = dimens.tableCellPadding
    val bold = style.copy(fontWeight = FontWeight.Bold)
    BoxWithConstraints(Modifier.background(LocalMarkdownColors.current.tableBackground, RoundedCornerShape(dimens.tableCornerSize))) {
        val available = constraints.maxWidth
        Layout(
            content = {
                rows.forEachIndexed { r, cells ->
                    // Linha com menos células que o cabeçalho ganha células vazias; a mais é descartada, como no GitHub.
                    for (c in 0 until columns) Box(Modifier.padding(padding)) { cells.getOrNull(c)?.let { cell(it, if (r == 0) bold else style) } }
                }
                repeat(rows.size - 1) { MarkdownDivider() }
            },
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) { measurables, _ ->
            val minCap = CELL_MIN_CAP.roundToPx()
            val cellCount = rows.size * columns
            val maxW = IntArray(columns)
            val minW = IntArray(columns)
            for (i in 0 until cellCount) {
                val c = i % columns
                maxW[c] = max(maxW[c], measurables[i].maxIntrinsicWidth(Constraints.Infinity))
                minW[c] = max(minW[c], measurables[i].minIntrinsicWidth(Constraints.Infinity))
            }
            // Palavra longa só quebra no meio quando, inteira, empurraria a tabela para fora da tela: baixa as colunas
            // mais largas a um teto comum, o maior que cabe, sem descer de minCap.
            if (minW.sum() > available) {
                var low = minCap
                var high = minW.max()
                while (low < high) {
                    val mid = (low + high + 1) / 2
                    if (minW.sumOf { min(it, mid) } <= available) low = mid else high = mid - 1
                }
                for (c in 0 until columns) minW[c] = min(minW[c], low)
            }
            val sumMax = maxW.sum()
            val sumMin = minW.sum()
            val widths = when {
                sumMax <= available -> maxW
                sumMin >= available -> minW
                else -> {
                    // Reparte a sobra entre as colunas na proporção do quanto cada uma ainda quer crescer.
                    val spare = (available - sumMin).toLong()
                    val wants = (sumMax - sumMin).toLong()
                    IntArray(columns) { minW[it] + ((maxW[it] - minW[it]) * spare / wants).toInt() }
                }
            }
            val width = widths.sum()
            val placeables = List(cellCount) { measurables[it].measure(Constraints.fixedWidth(widths[it % columns])) }
            val heights = IntArray(rows.size) { r -> (0 until columns).maxOf { placeables[r * columns + it].height } }
            val dividers = measurables.subList(cellCount, measurables.size).map { it.measure(Constraints.fixedWidth(width)) }
            val height = heights.sum() + dividers.sumOf { it.height }
            layout(width, height) {
                var y = 0
                heights.forEachIndexed { r, h ->
                    var x = 0
                    for (c in 0 until columns) { placeables[r * columns + c].place(x, y); x += widths[c] }
                    y += h
                    dividers.getOrNull(r)?.let { it.place(0, y); y += it.height }
                }
            }
        }
    }
}

/** Célula padrão: imagem pelo componente do Markdown, o resto como texto com links e estilos. */
internal val wrappingTable: MarkdownComponent = { model ->
    val components = LocalMarkdownComponents.current
    val settings = annotatorSettings()
    ChatTable(model.content, model.node, model.typography.table) { cell, style ->
        if (cell.children.any { it.type == IMAGE }) MarkdownElement(node = cell, components = components, content = model.content, includeSpacer = false)
        else MarkdownBasicText(model.content.buildMarkdownAnnotatedString(cell, style, settings), style)
    }
}
