package br.com.xlinx.habblaud.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import br.com.xlinx.habblaud.LocalArtifactPreview
import br.com.xlinx.habblaud.desktopArtifactPreview
import br.com.xlinx.habblaud.LocalDesktopWindow
import br.com.xlinx.habblaud.LocalNotificationPlatform
import br.com.xlinx.habblaud.NotificationPlatform
import br.com.xlinx.habblaud.ZaplaudApp
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.desktopInstanceLockPath
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import br.com.xlinx.habblaud.dispatchDesktopBack
import br.com.xlinx.habblaud.KeyShortcut
import br.com.xlinx.habblaud.dispatchDesktopShortcut
import br.com.xlinx.habblaud.resources.Res
import br.com.xlinx.habblaud.resources.ic_zaplaud
import br.com.xlinx.habblaud.resources.tray_open
import br.com.xlinx.habblaud.resources.tray_quit
import dev.nucleusframework.composenativetray.tray.api.Tray
import java.awt.Desktop
import java.awt.EventQueue
import java.awt.desktop.AppReopenedListener
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle

@OptIn(ExperimentalTextApi::class)
private fun desktopTypography(): Typography {
    val base = Typography()
    // Uma família com as duas faces evita que o sistema sintetize o negrito a partir da regular.
    val name = listOf("Noto Sans", "Arial", "DejaVu Sans").firstOrNull { name ->
        FontMgr.default.matchFamily(name).use { faces ->
            faces.matchStyle(FontStyle.NORMAL)?.use { it.fontStyle.weight == 400 } == true &&
                faces.matchStyle(FontStyle.BOLD)?.use { it.fontStyle.weight >= 700 } == true
        }
    } ?: return base
    val family = FontFamily(name)
    return base.copy(
        bodyLarge = base.bodyLarge.copy(fontFamily = family, fontWeight = FontWeight.Light, letterSpacing = 0.sp),
        bodyMedium = base.bodyMedium.copy(fontFamily = family),
        bodySmall = base.bodySmall.copy(fontFamily = family),
        titleLarge = base.titleLarge.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        // A lista reserva o negrito para conversas não lidas.
        titleMedium = base.titleMedium.copy(fontFamily = family, fontWeight = FontWeight.Light, letterSpacing = 0.5.sp),
        titleSmall = base.titleSmall.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        headlineMedium = base.headlineMedium.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        headlineSmall = base.headlineSmall.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        labelLarge = base.labelLarge.copy(fontFamily = family),
        labelMedium = base.labelMedium.copy(fontFamily = family),
        labelSmall = base.labelSmall.copy(fontFamily = family),
    )
}

/** No Xwayland o app_id da janela é o WM_CLASS; "zaplaud" casa com zaplaud.desktop e o dock acha o ícone. Só existe no Linux (XToolkit). */
private fun linuxWmClass() = runCatching {
    val toolkit = java.awt.Toolkit.getDefaultToolkit()
    toolkit.javaClass.getDeclaredField("awtAppClassName").apply { isAccessible = true }.set(toolkit, "zaplaud")
}

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    FileChannel.open(desktopInstanceLockPath(), CREATE, WRITE).use { channel ->
        val lock = channel.tryLock()
        linuxWmClass()
        if (lock == null) {
            application {
                DialogWindow(onCloseRequest = ::exitApplication, title = "Zaplaud", resizable = false) {
                    MaterialTheme {
                        Column(Modifier.padding(24.dp)) {
                            Text("O Zaplaud já está aberto")
                            TextButton(onClick = ::exitApplication) { Text("OK") }
                        }
                    }
                }
            }
            return
        }
        lock.use {
            application {
                CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides desktopErrors) {
                    DesktopApp()
                }
            }
        }
    }
}

/** Ctrl/Cmd com "+", "-" ou "0": passo da fonte da interface (1, -1 ou 0 = normal); null para outras teclas. */
private fun fontScaleStep(e: KeyEvent): Int? =
    if (e.type != KeyEventType.KeyDown || !(e.isCtrlPressed || e.isMetaPressed) || e.isAltPressed) null
    else when (e.key) {
        Key.Equals, Key.Plus, Key.NumPadAdd -> 1
        Key.Minus, Key.NumPadSubtract -> -1
        Key.Zero, Key.NumPad0 -> 0
        else -> null
    }

@Composable
private fun androidx.compose.ui.window.ApplicationScope.DesktopApp() {
    val state = rememberWindowState(size = DpSize(1100.dp, 760.dp))
    val mac = remember { System.getProperty("os.name").startsWith("Mac", ignoreCase = true) }
    var windowOpen by remember { mutableStateOf(true) }
    var frame by remember { mutableStateOf<ComposeWindow?>(null) }
    fun closeWindow() { if (mac) windowOpen = false else exitApplication() }
    fun show() {
        state.isMinimized = false
        windowOpen = true
        frame?.let { it.toFront(); it.requestFocus() }
    }
    val fontStore = remember { LocalStateStore() }
    val scope = rememberCoroutineScope()
    val alerts = remember { DesktopAlerts({ windowOpen && frame?.isFocused == true }, ::show) }
    DisposableEffect(alerts) { onDispose { alerts.close() } }
    if (mac) DisposableEffect(Unit) {
        val desktop = Desktop.getDesktop()
        val reopened = AppReopenedListener { EventQueue.invokeLater { show() } }
        desktop.addAppEventListener(reopened)
        // ⌘Q e o "Encerrar" do AppleScript seguem o QuitHandler padrão do AWT, que encerra o processo.
        onDispose { desktop.removeAppEventListener(reopened) }
    }
    // Ícone na bandeja por StatusNotifierItem (DBus): é o que o waybar e o KDE mostram; a bandeja do AWT (XEmbed) não aparece neles.
    val openLabel = stringResource(Res.string.tray_open)
    val quitLabel = stringResource(Res.string.tray_quit)
    Tray(icon = Res.drawable.ic_zaplaud, tooltip = "Zaplaud", primaryAction = ::show) {
        Item(label = openLabel) { show() }
        Divider()
        Item(label = quitLabel) { exitApplication() }
    }
    // No macOS fechar só esconde: uma janela AWT descartada não solta suas superfícies (fica em NSApp.windows), e
    // recriá-la a cada reabertura somaria ~90 MB. Escondida, a conversa e o estado continuam como estavam.
    Window(onCloseRequest = ::closeWindow, state = state, visible = windowOpen, title = "Zaplaud",
        icon = painterResource(Res.drawable.ic_zaplaud),
        onPreviewKeyEvent = { e ->
            if (mac && e.type == KeyEventType.KeyDown && e.key == Key.W && e.isMetaPressed) {
                closeWindow()
                true
            } else false
        },
        onKeyEvent = { e ->
            val fontStep = fontScaleStep(e)
            if (fontStep != null) {
                scope.launch { fontStore.stepFontScale(fontStep) }
                true
            }
            else if (e.type == KeyEventType.KeyUp && e.key == Key.Escape) dispatchDesktopBack()
            else if (e.type != KeyEventType.KeyDown || !(e.isCtrlPressed || e.isMetaPressed)) false
            else when (e.key) {
                Key.F -> KeyShortcut.Search
                Key.J -> KeyShortcut.Aside
                Key.E -> KeyShortcut.DocumentClose.takeIf { e.isShiftPressed }
                Key.D -> KeyShortcut.Dismiss.takeIf { e.isShiftPressed }
                Key.N -> KeyShortcut.NewSession.takeIf { e.isShiftPressed }
                else -> null
            }?.let(::dispatchDesktopShortcut) ?: false
        }) {
        DisposableEffect(window) { frame = window; onDispose { frame = null } }
        CompositionLocalProvider(
            LocalDesktopWindow provides LocalWindowInfo.current,
            LocalArtifactPreview provides desktopArtifactPreview,
            LocalNotificationPlatform provides remember(alerts) {
                NotificationPlatform(available = true, setEnabled = alerts::setEnabled, openBackgroundSettings = {},
                    setEnabledFromSettings = { on, result -> alerts.setEnabled(on); result(on) }, whileOpenOnly = true)
            },
        ) {
            MaterialTheme(typography = remember { desktopTypography() }) { ZaplaudApp() }
        }
    }
}
