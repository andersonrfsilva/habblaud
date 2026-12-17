@file:OptIn(org.jetbrains.compose.resources.ExperimentalResourceApi::class)
package br.com.xlinx.habblaud
import br.com.xlinx.habblaud.resources.allStringResources

import androidx.compose.runtime.*
import androidx.compose.ui.text.input.TextFieldValue
import br.com.xlinx.habblaud.data.SessionKey
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.resources.StringResource

val pendingSession = MutableStateFlow<SessionKey?>(null)
val LocalDesktopWindow = staticCompositionLocalOf<androidx.compose.ui.platform.WindowInfo?> { null }

class NotificationPlatform(
    val available: Boolean,
    val setEnabled: (Boolean) -> Unit,
    val openBackgroundSettings: () -> Unit,
    val setEnabledFromSettings: (Boolean, (Boolean) -> Unit) -> Unit,
    val whileOpenOnly: Boolean = false,
    val restart: () -> Unit = { setEnabled(true) },
    val deliverable: () -> Boolean = { true },
)
val LocalNotificationPlatform = staticCompositionLocalOf<NotificationPlatform> {
    error("Android notification integration must be installed by the host")
}

@Composable expect fun PlatformBackHandler(enabled: Boolean = true, onBack: () -> Unit)
/**
 * Teclas de atalho do desktop (Cmd no macOS): Search Ctrl+F, Aside Ctrl+J (bate-papo paralelo),
 * DocumentClose Ctrl+Shift+E, Dismiss Ctrl+Shift+D, NewSession Ctrl+Shift+N.
 */
enum class KeyShortcut { Search, Aside, DocumentClose, Dismiss, NewSession }
@Composable expect fun PlatformShortcut(shortcut: KeyShortcut, enabled: Boolean, action: () -> Unit)
private class ShortcutEntry(var enabled: Boolean, var action: () -> Unit)
private val shortcutStacks = KeyShortcut.entries.associateWith { mutableListOf<ShortcutEntry>() }
/** Pilha comum aos hosts com teclado físico (desktop e Mac): o handler habilitado mais recente de cada atalho recebe a tecla. */
@Composable internal fun RegisterShortcut(shortcut: KeyShortcut, enabled: Boolean, action: () -> Unit) {
    val entry = remember { ShortcutEntry(enabled, action) }
    SideEffect { entry.enabled = enabled; entry.action = action }
    DisposableEffect(entry, shortcut) { val stack = shortcutStacks.getValue(shortcut); stack += entry; onDispose { stack -= entry } }
}
/** Chamada pelo host na tecla do atalho; true se algum handler consumiu. */
fun dispatchDesktopShortcut(shortcut: KeyShortcut): Boolean =
    shortcutStacks.getValue(shortcut).lastOrNull { it.enabled }?.let { it.action(); true } ?: false
expect fun platformSendsOnEnter(): Boolean
/** iOS com teclado físico (e Mac): o Return chega como ação do teclado, não como evento de tecla; a ação Enviar manda a mensagem. */
expect fun platformImeSends(): Boolean
/** Shift físico pressionado agora (iOS/Mac, onde o Return chega sem modificadores); nos outros, false. */
expect fun platformShiftPressed(): Boolean
/** A edição é só um "\n" no lugar da seleção, com o cursor logo depois: o Return do teclado. */
internal fun isReturnInsertion(old: TextFieldValue, new: TextFieldValue): Boolean =
    new.selection.collapsed && new.selection.start == old.selection.min + 1 &&
        new.text == old.text.replaceRange(old.selection.min, old.selection.max, "\n")
@Composable expect fun rememberAttachmentPicker(onResult: (List<String>) -> Unit): () -> Unit
@Composable expect fun animationsEnabled(): Boolean
@Composable expect fun appVersion(): String
expect fun uiNowMillis(): Long
expect fun platformEntryTime(at: Long, now: Long): String
expect fun platformRecentTime(at: Long, now: Long): String
expect fun platformDeadline(at: Long): String
expect fun retryAfterDeadline(value: String?, now: Long): Long
internal class UiStrings(private val values: Map<StringResource, String>) {
    operator fun invoke(resource: StringResource, vararg arguments: Any): String {
        val source = values.getValue(resource)
        if (arguments.isEmpty()) return source
        return FORMAT_TOKEN.replace(source) { match ->
            if (match.value == "%%") "%" else arguments[match.groupValues[1].toInt() - 1].toString()
        }
    }

    private companion object {
        val FORMAT_TOKEN = Regex("%%|%([0-9]+)\\$[sd]")
    }
}

@Composable
internal fun rememberUiStrings(): UiStrings? {
    val environment = org.jetbrains.compose.resources.rememberResourceEnvironment()
    var strings by remember { mutableStateOf<UiStrings?>(null) }
    LaunchedEffect(environment) {
        val resources = br.com.xlinx.habblaud.resources.Res.allStringResources.values
        val values = HashMap<StringResource, String>(resources.size)
        for (resource in resources) values[resource] = org.jetbrains.compose.resources.getString(environment, resource)
        strings = UiStrings(values)
    }
    return strings
}
