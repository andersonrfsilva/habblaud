@file:OptIn(org.jetbrains.compose.resources.ExperimentalResourceApi::class)
package br.com.xlinx.habblaud
import br.com.xlinx.habblaud.resources.Res
import br.com.xlinx.habblaud.resources.allStringResources
import br.com.xlinx.habblaud.resources.settings_notifications_blocked

import androidx.compose.runtime.*
import androidx.compose.ui.text.input.PlatformImeOptions
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.SessionKey
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.resources.StringResource

val pendingSession = MutableStateFlow<SessionKey?>(null)
val LocalDesktopWindow = staticCompositionLocalOf<androidx.compose.ui.platform.WindowInfo?> { null }
val LocalCompactSessionStatus = staticCompositionLocalOf { false }

/** Atualização pelo próprio app: fornecem o Android e o desktop empacotado. */
class AppUpdateUi(val settings: @Composable () -> Unit, val prompt: @Composable () -> Unit)
val LocalAppUpdateUi = staticCompositionLocalOf<AppUpdateUi?> { null }

class NotificationPlatform(
    val available: Boolean,
    val setEnabled: (Boolean) -> Unit,
    val openBackgroundSettings: () -> Unit,
    val setEnabledFromSettings: (Boolean, (Boolean) -> Unit) -> Unit,
    val whileOpenOnly: Boolean = false,
    val restart: () -> Unit = { setEnabled(true) },
    val deliverable: () -> Boolean = { true },
    val blockedHint: StringResource = Res.string.settings_notifications_blocked,
)
val LocalNotificationPlatform = staticCompositionLocalOf<NotificationPlatform> {
    error("Android notification integration must be installed by the host")
}

@Composable expect fun PlatformBackHandler(enabled: Boolean = true, onBack: () -> Unit)
/**
 * Teclas de atalho do desktop (Cmd no macOS): Search Ctrl+F, Aside Ctrl+J (bate-papo paralelo),
 * DocumentClose Ctrl+Shift+E, Dismiss Ctrl+Shift+D, NewSession Ctrl+Shift+N.
 * Send: Return sem modificadores no iPad/Mac (comando de tecla do AppDelegate); o desktop envia pelo próprio campo.
 */
enum class KeyShortcut { Search, Aside, DocumentClose, Dismiss, NewSession, Send }
@Composable expect fun PlatformShortcut(shortcut: KeyShortcut, enabled: Boolean, action: () -> Unit)
private class ShortcutEntry(var enabled: Boolean, var action: () -> Unit)
private val shortcutStacks = KeyShortcut.entries.associateWith { mutableListOf<ShortcutEntry>() }
/** Pilha comum aos hosts com teclado físico (desktop e Mac): o handler habilitado mais recente de cada atalho recebe a tecla. */
@Composable internal fun RegisterShortcut(shortcut: KeyShortcut, enabled: Boolean, action: () -> Unit) {
    val entry = remember { ShortcutEntry(enabled, action) }
    SideEffect { entry.enabled = enabled; entry.action = action }
    DisposableEffect(entry, shortcut) { val stack = shortcutStacks.getValue(shortcut); stack += entry; onDispose { stack -= entry } }
}
/** Algum handler habilitado para o atalho: o host só toma a tecla nesse caso (senão ela segue para o sistema). */
fun desktopShortcutReady(shortcut: KeyShortcut): Boolean = shortcutStacks.getValue(shortcut).any { it.enabled }
/** Chamada pelo host na tecla do atalho; true se algum handler consumiu. */
fun dispatchDesktopShortcut(shortcut: KeyShortcut): Boolean =
    shortcutStacks.getValue(shortcut).lastOrNull { it.enabled }?.let { it.action(); true } ?: false
expect fun platformSendsOnEnter(): Boolean
/** iOS com teclado físico (e Mac): o Return chega como ação do teclado, não como evento de tecla; a ação Enviar manda a mensagem. */
expect fun platformImeSends(): Boolean
/**
 * Mac (app do iPad): campo com a entrada nativa do UIKit. Na entrada do Compose, ⌘C/⌘V, o menu Editar e o Return
 * só funcionavam quando a view interna do Compose era o first responder; a nativa atende copy:/paste: e o Return.
 */
expect fun platformTextImeOptions(): PlatformImeOptions?
/**
 * Vai dentro de cada SelectionContainer. No Mac (app do iPad) o Compose ignora ⌘C no texto selecionado e o menu
 * Editar › Copiar não alcança a seleção; o gancho a deixa visível para o Copiar do AppDelegate. Nos demais, nada.
 */
@Composable expect fun SelectionCopyHook()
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

/**
 * Teto dos menus suspensos: no Mac (app do iPad) o popup chegou a medir o menu com altura infinita e o
 * verticalScroll interno derrubou o app (checkScrollableContainerConstraints). Com teto, o menu rola.
 */
internal val MENU_MAX_HEIGHT = 480.dp
