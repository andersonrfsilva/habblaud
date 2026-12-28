package br.com.xlinx.habblaud

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.TerminalEntry
import br.com.xlinx.habblaud.data.chatFlavour
import br.com.xlinx.habblaud.resources.*
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.model.rememberMarkdownState
import org.jetbrains.compose.resources.stringResource

/** Linhas de entrada ou saída à mostra antes de "Ver tudo". */
private const val PREVIEW_LINES = 12

/** Pensamentos e comentários do advisor: Markdown discreto, com a barra de citação ao lado. */
@Composable
internal fun ThoughtText(text: String, api: HabblaudApi) {
    val bar = MaterialTheme.colorScheme.outlineVariant
    val chat = chatMarkdownTypography()
    val small = MaterialTheme.typography.bodyMedium
    val typography = remember(chat, small) {
        object : MarkdownTypography by chat {
            override val text = small
            override val paragraph = small
            override val ordered = small
            override val bullet = small
            override val list = small
        }
    }
    Markdown(
        rememberMarkdownState(remember(text) { chatMarkdown(text) }, retainState = true, flavour = chatFlavour),
        modifier = Modifier.fillMaxWidth().drawBehind { drawRect(bar, size = Size(3.dp.toPx(), size.height)) }.padding(start = 12.dp),
        colors = markdownColor(text = MaterialTheme.colorScheme.onSurfaceVariant),
        typography = typography,
        components = remember(api) { conversationMarkdownComponents(api, null) },
    )
}

/** Uma ferramenta do turno: uma linha com o estado; o toque abre a entrada e os resultados. */
@Composable
internal fun ToolItem(tool: TerminalEntry, results: List<TerminalEntry>, keepPlace: (before: Float, now: () -> Float) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var headerY by remember { mutableFloatStateOf(0f) }
    val hold = { val before = headerY; keepPlace(before) { headerY } }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().onGloballyPositioned { headerY = it.positionInWindow().y }
                .clickable(onClickLabel = stringResource(if (expanded) Res.string.collapse else Res.string.expand), role = Role.Button) {
                    hold()
                    expanded = !expanded
                }
                .heightIn(min = 44.dp).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            val size = Modifier.size(16.dp)
            when {
                // Sem resultado pode ser ferramenta ainda rodando ou turno interrompido: o ícone não afirma qual.
                results.isEmpty() -> Icon(Icons.Default.MoreHoriz, stringResource(Res.string.tool_pending), size, tint = colors.onSurfaceVariant)
                results.any { it.error } -> Icon(Icons.Default.Close, stringResource(Res.string.tool_failed), size, tint = colors.error)
                else -> Icon(
                    Icons.Default.Check, stringResource(Res.string.tool_done), size,
                    tint = if (colors.background.luminance() < 0.5f) Color(0xFF7EE2A0) else Color(0xFF1A7F37),
                )
            }
            Text(
                tool.title ?: stringResource(Res.string.tools), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, size, tint = colors.onSurfaceVariant)
        }
        if (expanded) Column(Modifier.padding(start = 24.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tool.text.isNotBlank()) ToolText(stringResource(Res.string.tool_input), tool.text, hold = hold)
            results.forEach { result ->
                ToolText(stringResource(Res.string.tool_result), result.text, error = result.error, hold = hold)
                if (result.truncated) Text(stringResource(Res.string.result_truncated), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ToolText(label: String, text: String, error: Boolean = false, hold: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    var all by rememberSaveable { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.surfaceVariant.copy(alpha = 0.5f)).padding(horizontal = 10.dp)) {
        DisableSelection {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = if (error) colors.error else colors.onSurfaceVariant)
                Action(stringResource(Res.string.copy)) { clipboard.setText(AnnotatedString(text)) }
            }
        }
        Text(
            text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = colors.onSurface,
            maxLines = if (all) Int.MAX_VALUE else PREVIEW_LINES, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!all) cut = it.hasVisualOverflow },
        )
        if (all || cut) DisableSelection { Action(stringResource(if (all) Res.string.show_less else Res.string.show_all)) { hold(); all = !all } }
        else Spacer(Modifier.height(10.dp))
    }
}

// Sem TextButton: em item de lista reciclado a semântica do Material3 quebra no desktop (ver AsidePane).
@Composable
private fun Action(label: String, onClick: () -> Unit) = Text(
    label, Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp, vertical = 12.dp),
    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
)
