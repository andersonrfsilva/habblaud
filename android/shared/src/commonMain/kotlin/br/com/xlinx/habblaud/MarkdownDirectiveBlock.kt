package br.com.xlinx.habblaud

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.DIRECTIVE_LINE
import br.com.xlinx.habblaud.data.DirectiveElementType
import br.com.xlinx.habblaud.data.DirectiveKind
import br.com.xlinx.habblaud.data.DirectiveKind.*
import br.com.xlinx.habblaud.resources.*
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.LocalMarkdownTypography
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.model.MarkdownTypography
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Mantém o cabeçalho no lugar quando um bloco abre ou fecha: a lista da conversa cresce para cima. */
internal val LocalKeepPlace = staticCompositionLocalOf<(before: Float, now: () -> Float) -> Unit> { { _, _ -> } }

private class CalloutLook(val label: StringResource, val icon: ImageVector, val light: Color, val dark: Color)

private fun look(kind: DirectiveKind): CalloutLook? = when (kind) {
    NOTE -> CalloutLook(Res.string.callout_note, Icons.Outlined.Info, Color(0xFF0969DA), Color(0xFF8AB4F8))
    TIP -> CalloutLook(Res.string.callout_tip, Icons.Outlined.Lightbulb, Color(0xFF1A7F37), Color(0xFF7EE2A0))
    IMPORTANT -> CalloutLook(Res.string.callout_important, Icons.Outlined.PriorityHigh, Color(0xFF8250DF), Color(0xFFD2A8FF))
    WARNING -> CalloutLook(Res.string.callout_warning, Icons.Outlined.WarningAmber, Color(0xFF9A6700), Color(0xFFF2CC60))
    CAUTION -> CalloutLook(Res.string.callout_caution, Icons.Outlined.ErrorOutline, Color(0xFFCF222E), Color(0xFFFFA198))
    INSIGHT -> CalloutLook(Res.string.callout_insight, Icons.Outlined.AutoAwesome, Color(0xFF0F766E), Color(0xFF7DD3C7))
    DETAILS, GROUP, PANEL, LIST -> null
}

/**
 * Componente `custom` do Markdown. A biblioteca só desce nos filhos de um tipo desconhecido quando não há `custom`;
 * por isso o `else` faz o mesmo que ela faria.
 */
@Composable
internal fun DirectiveOrChildren(type: IElementType, model: MarkdownComponentModel, find: FindRowRender?) {
    when (type) {
        DIRECTIVE_LINE -> Unit
        is DirectiveElementType -> DirectiveView(type.kind, model, find)
        else -> {
            val components = LocalMarkdownComponents.current
            model.node.children.forEach { MarkdownElement(it, components, model.content) }
        }
    }
}

@Composable
private fun DirectiveView(kind: DirectiveKind, model: MarkdownComponentModel, find: FindRowRender?) {
    // O título é o PARAGRAPH colado à marca; o do conteúdo vem depois de uma quebra de linha.
    val title = model.node.children.getOrNull(1)?.takeIf { it.type == MarkdownElementTypes.PARAGRAPH }
    val body = model.node.children.drop(if (title == null) 1 else 2).filter { it.type != MarkdownTokenTypes.EOL && it.type != DIRECTIVE_LINE }
    val look = look(kind)
    when {
        look != null -> {
            val tone = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) look.dark else look.light
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .drawBehind {
                        drawRect(tone.copy(alpha = 0.10f))
                        drawRect(tone, size = size.copy(width = 4.dp.toPx()))
                    }
                    .padding(start = 14.dp, top = 8.dp, end = 10.dp, bottom = 10.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Com título, o tipo do aviso só existe na cor e no ícone: o leitor de tela precisa ouvi-lo.
                    Icon(look.icon, contentDescription = if (title == null) null else stringResource(look.label), Modifier.padding(top = 2.dp).size(18.dp), tint = tone)
                    if (title == null) Text(stringResource(look.label), color = tone, style = MaterialTheme.typography.titleSmall)
                    else DirectiveTitle(model, title)
                }
                DirectiveBody(model, body)
            }
        }
        kind == DETAILS -> Details(model, title, body, find)
        kind == PANEL -> Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).outline().padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            title?.let { DirectiveTitle(model, it) }
            DirectiveBody(model, body)
        }
        else -> Column(Modifier.fillMaxWidth()) {
            title?.let { DirectiveTitle(model, it) }
            DirectiveBody(model, body)
        }
    }
}

@Composable
private fun Modifier.outline() = border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))

@Composable
private fun Details(model: MarkdownComponentModel, title: ASTNode?, body: List<ASTNode>, find: FindRowRender?) {
    var opened by rememberSaveable { mutableStateOf(false) }
    // A busca conta também o que está recolhido; o bloco com resultado precisa estar na tela para receber a rolagem.
    val expanded = opened || find != null && body.any { node -> find.blocks.any { it in node.startOffset until node.endOffset } }
    var headerY by remember { mutableFloatStateOf(0f) }
    val keepPlace = LocalKeepPlace.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).outline()) {
        Row(
            Modifier.fillMaxWidth().onGloballyPositioned { headerY = it.positionInWindow().y }
                .clickable(onClickLabel = stringResource(if (expanded) Res.string.collapse else Res.string.expand), role = Role.Button) {
                    val before = headerY
                    keepPlace(before) { headerY }
                    opened = !expanded
                }
                .heightIn(min = 48.dp).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (title == null) Text(stringResource(Res.string.details_label), style = MaterialTheme.typography.titleSmall)
                else DirectiveTitle(model, title)
            }
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, Modifier.size(20.dp))
        }
        if (expanded) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) { DirectiveBody(model, body) }
    }
}

/** Passa pelo componente de parágrafo da conversa: links, negrito e destaque da busca funcionam no título. */
@Composable
private fun DirectiveTitle(model: MarkdownComponentModel, node: ASTNode) {
    val typography = LocalMarkdownTypography.current
    val bold = remember(typography) { object : MarkdownTypography by typography {
        override val paragraph = typography.paragraph.copy(fontWeight = FontWeight.SemiBold)
    } }
    CompositionLocalProvider(LocalMarkdownTypography provides bold) {
        MarkdownElement(node, LocalMarkdownComponents.current, model.content, includeSpacer = false)
    }
}

@Composable
private fun DirectiveBody(model: MarkdownComponentModel, body: List<ASTNode>) {
    val components = LocalMarkdownComponents.current
    body.forEach { MarkdownElement(it, components, model.content) }
}
