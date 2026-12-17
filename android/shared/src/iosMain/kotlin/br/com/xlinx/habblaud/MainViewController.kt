@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package br.com.xlinx.habblaud

import androidx.compose.runtime.*
import androidx.compose.ui.ComposeUiFlags
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.isDialogAnimationEnabled
import androidx.compose.ui.window.ComposeUIViewController
import platform.Foundation.*
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.GameController.GCKeyboard
import platform.darwin.NSObject
import br.com.xlinx.habblaud.data.retainPickedDocuments
import br.com.xlinx.habblaud.data.discardPickedDocuments
import br.com.xlinx.habblaud.data.LocalStateStore
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

private val LocalPresenter = staticCompositionLocalOf<UIViewController> { error("Compose host controller is missing") }
private val fontScope = MainScope()
private val fontStore by lazy { LocalStateStore() }

/** Comandos ⌘+, ⌘- e ⌘0 do menu (AppDelegate): 1 aumenta, -1 diminui, 0 volta ao normal. */
fun stepFontScale(step: Int) {
    fontScope.launch { fontStore.stepFontScale(step) }
}

@OptIn(ExperimentalComposeUiApi::class)
fun MainViewController(): UIViewController {
    // Compose 1.12.2: fechar diálogo animado com mouse (Mac, iPad com trackpad) aborta o app
    // em DialogAppearanceController.hideDialogWithAnimation ao remover a camada. Sem animação, a camada fecha direto.
    ComposeUiFlags.isDialogAnimationEnabled = false
    installIosErrorReporting()
    lateinit var controller: UIViewController
    controller = ComposeUIViewController {
        CompositionLocalProvider(
            LocalPresenter provides controller,
            LocalNotificationPlatform provides iosNotificationPlatform(),
            LocalArtifactPreview provides iosArtifactPreview,
        ) {
            ZaplaudApp()
        }
    }
    return controller
}

// Navigation always has an explicit accessible back control on iPad.
@Composable actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) { }
@Composable actual fun PlatformShortcut(shortcut: KeyShortcut, enabled: Boolean, action: () -> Unit) { }
// O Compose no iOS consome o Enter antes dos modificadores (vira insertText("\n")); o envio vem de platformImeSends.
actual fun platformSendsOnEnter(): Boolean = true
// shortcut: lido ao compor o campo; conectar o teclado com o campo já aberto só vale ao reabrir a conversa.
actual fun platformImeSends(): Boolean = NSProcessInfo.processInfo.let { it.isMacCatalystApp() || it.isiOSAppOnMac() } ||
    GCKeyboard.coalescedKeyboard != null
@Composable actual fun appVersion(): String = remember {
    val bundle = NSBundle.mainBundle
    val name = bundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: return@remember ""
    val code = bundle.objectForInfoDictionaryKey("CFBundleVersion") as? String ?: return@remember ""
    "$name ($code)"
}
@Composable actual fun animationsEnabled(): Boolean {
    var enabled by remember { mutableStateOf(!UIAccessibilityIsReduceMotionEnabled()) }
    DisposableEffect(Unit) {
        val token = NSNotificationCenter.defaultCenter.addObserverForName(UIAccessibilityReduceMotionStatusDidChangeNotification, null, NSOperationQueue.mainQueue) {
            enabled = !UIAccessibilityIsReduceMotionEnabled()
        }
        onDispose { NSNotificationCenter.defaultCenter.removeObserver(token) }
    }
    return enabled
}
@Composable actual fun rememberAttachmentPicker(onResult: (List<String>) -> Unit): () -> Unit {
    val callback by rememberUpdatedState(onResult)
    val presenter = LocalPresenter.current
    val pendingTokens = remember { mutableListOf<String>() }
    DisposableEffect(Unit) {
        onDispose { discardPickedDocuments(pendingTokens); pendingTokens.clear() }
    }
    val delegate = remember {
        object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                var tokens = emptyList<String>()
                try {
                    tokens = retainPickedDocuments(didPickDocumentsAtURLs.filterIsInstance<NSURL>())
                    pendingTokens.addAll(tokens)
                    callback(tokens)
                } catch (_: Throwable) {
                    runCatching { discardPickedDocuments(tokens) }
                    pendingTokens.removeAll(tokens)
                    runCatching { callback(emptyList()) }
                }
            }
            override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                runCatching { callback(emptyList()) }
            }
        }
    }
    return {
        discardPickedDocuments(pendingTokens)
        pendingTokens.clear()
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = false)
        picker.allowsMultipleSelection = true
        picker.delegate = delegate
        check(presenter.view.window != null) { "The document picker requires a visible application window" }
        var visiblePresenter = presenter
        while (visiblePresenter.presentedViewController != null) visiblePresenter = requireNotNull(visiblePresenter.presentedViewController)
        visiblePresenter.presentViewController(picker, animated = true, completion = null)
    }
}
actual fun uiNowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()
private fun date(at: Long) = NSDate.dateWithTimeIntervalSince1970(at.toDouble() / 1000)
actual fun platformEntryTime(at: Long, now: Long): String {
    val formatter = NSDateFormatter()
    formatter.locale = NSLocale.localeWithLocaleIdentifier("pt_BR")
    formatter.dateFormat = if (NSCalendar.currentCalendar.isDate(date(at), inSameDayAsDate = date(now))) "HH:mm" else "dd/MM HH:mm"
    return formatter.stringFromDate(date(at))
}
actual fun platformRecentTime(at: Long, now: Long): String {
    val formatter = NSDateFormatter()
    formatter.locale = NSLocale.localeWithLocaleIdentifier("pt_BR")
    val time = date(at)
    formatter.dateFormat = "yyyy"
    val sameYear = formatter.stringFromDate(time) == formatter.stringFromDate(date(now))
    formatter.dateFormat = if (sameYear) "dd/MM HH:mm" else "dd/MM/yyyy HH:mm"
    return formatter.stringFromDate(time)
}
actual fun platformDeadline(at: Long): String {
    val formatter = NSDateFormatter()
    formatter.locale = NSLocale.localeWithLocaleIdentifier("pt_BR")
    formatter.dateStyle = NSDateFormatterShortStyle
    formatter.timeStyle = NSDateFormatterShortStyle
    return formatter.stringFromDate(date(at))
}
actual fun retryAfterDeadline(value: String?, now: Long): Long {
    val maximum = now + 86_400_000L
    val seconds = value?.toLongOrNull()?.coerceIn(0, 86_400)
    if (seconds != null) return now + seconds * 1000
    val formatter = NSDateFormatter()
    formatter.locale = NSLocale.localeWithLocaleIdentifier("en_US_POSIX")
    formatter.timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
    formatter.dateFormat = "EEE',' dd MMM yyyy HH':'mm':'ss z"
    return value?.let { formatter.dateFromString(it) }?.let { (it.timeIntervalSince1970 * 1000).toLong().coerceIn(now, maximum) } ?: (now + 60_000)
}
