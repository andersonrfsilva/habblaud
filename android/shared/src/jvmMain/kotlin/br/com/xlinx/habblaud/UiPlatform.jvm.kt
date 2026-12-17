package br.com.xlinx.habblaud

import androidx.compose.runtime.*
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.awt.FileDialog
import java.awt.Frame
import br.com.xlinx.habblaud.resources.Res
import br.com.xlinx.habblaud.resources.attach_files
import org.jetbrains.compose.resources.stringResource

private class BackEntry(var enabled: Boolean, var onBack: () -> Unit)
private val backStack = mutableListOf<BackEntry>()
@Composable actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    val entry = remember { BackEntry(enabled, onBack) }
    SideEffect { entry.enabled = enabled; entry.onBack = onBack }
    DisposableEffect(entry) { backStack += entry; onDispose { backStack -= entry } }
}
/** Chamada pelo host ao soltar Esc; true se algum handler consumiu. */
fun dispatchDesktopBack(): Boolean = backStack.lastOrNull { it.enabled }?.let { it.onBack(); true } ?: false
/** Atalho de teclado do desktop: o handler habilitado mais recente de cada pilha recebe a tecla. */
private class ShortcutEntry(var enabled: Boolean, var action: () -> Unit)
@Composable private fun RegisterShortcut(stack: MutableList<ShortcutEntry>, enabled: Boolean, action: () -> Unit) {
    val entry = remember { ShortcutEntry(enabled, action) }
    SideEffect { entry.enabled = enabled; entry.action = action }
    DisposableEffect(entry) { stack += entry; onDispose { stack -= entry } }
}
private fun dispatch(stack: List<ShortcutEntry>): Boolean = stack.lastOrNull { it.enabled }?.let { it.action(); true } ?: false
private val searchStack = mutableListOf<ShortcutEntry>()
private val asideStack = mutableListOf<ShortcutEntry>()
@Composable actual fun PlatformSearchShortcut(enabled: Boolean, onSearch: () -> Unit) = RegisterShortcut(searchStack, enabled, onSearch)
@Composable actual fun PlatformAsideShortcut(enabled: Boolean, onToggle: () -> Unit) = RegisterShortcut(asideStack, enabled, onToggle)
/** Chamada pelo host em Ctrl+F/Cmd+F; true se algum handler consumiu. */
fun dispatchDesktopSearch(): Boolean = dispatch(searchStack)
/** Chamada pelo host em Ctrl+J/Cmd+J; true se algum handler consumiu. */
fun dispatchDesktopAside(): Boolean = dispatch(asideStack)
actual val resizeHorizontalPointer = androidx.compose.ui.input.pointer.PointerIcon(java.awt.Cursor(java.awt.Cursor.E_RESIZE_CURSOR))
actual fun platformSendsOnEnter(): Boolean = true
@Composable actual fun rememberAttachmentPicker(onResult: (List<String>) -> Unit): () -> Unit {
    val callback by rememberUpdatedState(onResult)
    val title = stringResource(Res.string.attach_files)
    return {
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        try {
            dialog.isMultipleMode = true
            dialog.isVisible = true
            callback(dialog.files.map { it.toPath().toUri().toString() })
        } finally { dialog.dispose() }
    }
}
@Composable actual fun animationsEnabled(): Boolean = LocalDesktopWindow.current?.isWindowFocused != false
@Composable actual fun appVersion(): String = ""
actual fun uiNowMillis(): Long = System.currentTimeMillis()
actual fun platformEntryTime(at: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(at).atZone(zone)
    return time.format(DateTimeFormatter.ofPattern(if (time.toLocalDate() == Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) "HH:mm" else "dd/MM HH:mm"))
}
actual fun platformRecentTime(at: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    val time = Instant.ofEpochMilli(at).atZone(zone)
    val pattern = if (time.year == Instant.ofEpochMilli(now).atZone(zone).year) "dd/MM HH:mm" else "dd/MM/yyyy HH:mm"
    return time.format(DateTimeFormatter.ofPattern(pattern))
}
actual fun platformDeadline(at: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.forLanguageTag("pt-BR")).format(Date(at))
actual fun retryAfterDeadline(value: String?, now: Long): Long {
    val maximum = now + 86_400_000L
    val seconds = value?.toLongOrNull()?.coerceIn(0, 86_400)
    return if (seconds != null) now + seconds * 1000
    else runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli().coerceIn(now, maximum) }.getOrDefault(now + 60_000)
}
