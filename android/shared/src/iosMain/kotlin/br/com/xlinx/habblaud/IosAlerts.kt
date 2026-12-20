package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import br.com.xlinx.habblaud.data.AgentEvent
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.alertBody
import br.com.xlinx.habblaud.data.alertSubtitle
import br.com.xlinx.habblaud.data.watchAlerts
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import br.com.xlinx.habblaud.resources.Res
import br.com.xlinx.habblaud.resources.settings_notifications_refused
import kotlinx.coroutines.launch
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UserNotifications.*
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Avisos locais (permissão pedida, resposta pronta) no iPad e no Mac, com as mesmas regras do desktop:
 * só enquanto o processo vive e só quando o app não está em primeiro plano. Tocar no aviso abre a sessão.
 */
// Objeto Kotlin não pode estender classe Objective-C no Kotlin/Native (falha no link do framework); uma instância global faz o papel.
private class IosAlertsCenter : NSObject(), UNUserNotificationCenterDelegateProtocol {
    private val scope = MainScope()
    private var job: Job? = null
    // O delegate do centro é fraco: este objeto global o mantém vivo. Identificador do aviso → sessão.
    private val sessions = mutableMapOf<String, SessionKey>()
    private var next = 0L
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    // Avisos chegados com o app fora do primeiro plano: viram o número no ícone e zeram quando o app é ativado.
    private val unseen = mutableSetOf<String>()

    init {
        center.delegate = this
        NSNotificationCenter.defaultCenter.addObserverForName(UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue) { _ ->
            unseen.clear(); updateBadge()
        }
    }

    @Suppress("DEPRECATION") // setBadgeCount exige iOS 16; o alvo mínimo é 14.
    private fun updateBadge() { UIApplication.sharedApplication.applicationIconBadgeNumber = unseen.size.toLong() }

    /** Última resposta do sistema ao pedido de permissão; null antes do primeiro pedido. */
    var granted: Boolean? = null
        private set

    fun authorize(result: (Boolean) -> Unit) {
        center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge) { granted, error ->
            // Com as notificações desligadas nos Ajustes, o sistema devolve erro sem perguntar; sem o log a recusa some.
            error?.let { NSLog("Zaplaud avisos: permissão recusada: %@", "${it.domain} ${it.code} ${it.localizedDescription}") }
            dispatch_async(dispatch_get_main_queue()) { this.granted = granted; result(granted) }
        }
    }

    fun setEnabled(on: Boolean) {
        job?.cancel()
        job = if (on) scope.launch {
            var multiple = false
            watchAlerts(LocalStateStore(), onServers = { multiple = it > 1 }, notify = { event -> launch { show(event, multiple) } },
                withdraw = { key -> withdraw(key) })
        } else null
    }

    private suspend fun show(event: AgentEvent, multiple: Boolean) {
        if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive) return
        val key = event.session.key
        val content = UNMutableNotificationContent()
        content.setTitle(event.session.characterName ?: event.session.title)
        content.setBody(alertBody(event) + (alertSubtitle(event, multiple)?.let { " · $it" } ?: ""))
        content.setSound(UNNotificationSound.defaultSound)
        // Um aviso por sessão: o novo substitui o anterior da mesma conversa, como no desktop.
        val id = sessions.entries.firstOrNull { it.value == key }?.key ?: "zaplaud-${next++}"
        sessions[id] = key
        center.addNotificationRequest(UNNotificationRequest.requestWithIdentifier(id, content, null), null)
        unseen += id
        updateBadge()
        macAttention?.invoke()
    }

    private fun withdraw(key: SessionKey) {
        val ids = sessions.filterValues { it == key }.keys.toList()
        if (ids.isEmpty()) return
        center.removeDeliveredNotificationsWithIdentifiers(ids)
        if (unseen.removeAll(ids)) updateBadge()
    }

    override fun userNotificationCenter(center: UNUserNotificationCenter, willPresentNotification: UNNotification,
        withCompletionHandler: (UNNotificationPresentationOptions) -> Unit) {
        withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionList)
    }

    override fun userNotificationCenter(center: UNUserNotificationCenter, didReceiveNotificationResponse: UNNotificationResponse,
        withCompletionHandler: () -> Unit) {
        val id = didReceiveNotificationResponse.notification.request.identifier
        dispatch_async(dispatch_get_main_queue()) { sessions[id]?.let { pendingSession.value = it } }
        withCompletionHandler()
    }
}

private val IosAlerts = IosAlertsCenter()

/** Pula o ícone no Dock (só no Mac): o AppDelegate liga ao NSApplication, que o Kotlin do Catalyst não enxerga. */
var macAttention: (() -> Unit)? = null

@Composable
internal fun iosNotificationPlatform(): NotificationPlatform = remember {
    NotificationPlatform(
        available = true,
        setEnabled = { on -> if (on) IosAlerts.authorize { IosAlerts.setEnabled(it) } else IosAlerts.setEnabled(false) },
        openBackgroundSettings = {},
        setEnabledFromSettings = { on, result ->
            if (on) IosAlerts.authorize { granted -> IosAlerts.setEnabled(granted); result(granted) }
            else { IosAlerts.setEnabled(false); result(false) }
        },
        whileOpenOnly = true,
        deliverable = { IosAlerts.granted != false },
        blockedHint = Res.string.settings_notifications_refused,
    )
}
