package br.com.xlinx.habblaud.data

import br.com.xlinx.habblaud.resources.Res
import br.com.xlinx.habblaud.resources.notify_batch
import br.com.xlinx.habblaud.resources.notify_permission
import br.com.xlinx.habblaud.resources.notify_public
import br.com.xlinx.habblaud.resources.notify_question
import br.com.xlinx.habblaud.resources.notify_waiting
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

suspend fun watchAlerts(
    store: LocalStateStore,
    onServers: (Int) -> Unit,
    notify: (AgentEvent) -> Unit,
    withdraw: (SessionKey) -> Unit = {},
) {
    val origins = store.servers().filter { UrlPolicy.origin(it) == it }
    if (origins.isEmpty() || !store.notificationsEnabled()) return
    onServers(origins.size)
    supervisorScope {
        val rules = MutableStateFlow(store.notificationRules.first())
        val refresh = launch { store.notificationRules.collect { rules.value = it } }
        fun deliver(event: AgentEvent) { if (rules.value.allows(event)) notify(event) }
        try {
            origins.map { origin -> launch {
                var api: HabblaudApi? = null
                var fallbackJob: Job? = null
                try {
                    val serverApi = HabblaudApi(origin).also { api = it }
                    val sessions = SessionRepository(serverApi)
                    val streams = ConversationRepository(serverApi)
                    var current = emptyList<SessionItem>()
                    var previous: Map<SessionKey, AgentWatch>? = null
                    var firstSnapshot = true
                    var typedNoticeSeen = false
                    val lock = Mutex()
                    val fallback = linkedMapOf<SessionKey, AgentEvent>()
                    while (currentCoroutineContext().isActive) {
                        var permanentFailure = false
                        try {
                            // Servidores antigos ignoram a opção e enviam o snapshot completo no mesmo formato.
                            streams.stream("/api/stream?view=alerts").collect { event -> lock.withLock {
                                when (event) {
                                    is StreamEvent.Failure -> if (event.status in setOf(-1, 401, 403)) permanentFailure = true else Unit
                                    is StreamEvent.Reconnecting -> Unit
                                    is StreamEvent.Connected -> {
                                        firstSnapshot = true
                                        typedNoticeSeen = false
                                    }
                                    is StreamEvent.Data -> when (event.type) {
                                        "snapshot" -> {
                                            current = withContext(Dispatchers.Default) { sessions.snapshot(event.data) }
                                            val next = watchOf(current)
                                            previous?.let { before ->
                                                withdrawnSessions(before, next).forEach { key -> fallback.remove(key); withdraw(key) }
                                                val changes = agentEvents(before, current, useFallback = useSnapshotDiff(firstSnapshot, typedNoticeSeen))
                                                for (change in changes) {
                                                    val key = change.session.key
                                                    val promoted = change is AgentEvent.Permission && change.requestId != null && before[key]?.permissionId != null
                                                    if (firstSnapshot || promoted) {
                                                        fallback.remove(key)
                                                        deliver(change)
                                                    } else fallback[key] = change
                                                }
                                                // O servidor novo manda notice logo depois do snapshot no mesmo lote.
                                                if (fallback.isNotEmpty() && fallbackJob?.isActive != true) fallbackJob = launch {
                                                    delay(250)
                                                    lock.withLock { fallback.values.forEach(::deliver); fallback.clear(); fallbackJob = null }
                                                }
                                            }
                                            previous = next
                                            firstSnapshot = false
                                        }
                                        "notice" -> {
                                            val notice = runCatching { wireJson.parseToJsonElement(event.data) }.getOrNull() as? JsonObject
                                            if (notice?.string("kind") != null) {
                                                typedNoticeSeen = true
                                                fallback.clear()
                                                noticeEvent(notice, current)?.let(::deliver)
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                            } }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            // Falha inesperada neste servidor não derruba os demais nem o serviço de alertas.
                        }
                        // Fim do stream: erro definitivo (-1, 401, 403) para; senão tenta de novo daqui a pouco.
                        if (permanentFailure) return@launch
                        delay(30_000)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                } finally {
                    fallbackJob?.cancel()
                    api?.close()
                }
            } }.joinAll()
        } finally {
            refresh.cancel()
        }
    }
}

internal fun alertText(event: AgentEvent.Permission): StringResource = when (event.wait) {
    WaitKind.Permission -> Res.string.notify_permission
    WaitKind.Question -> Res.string.notify_question
    WaitKind.Terminal -> Res.string.notify_waiting
}

internal fun alertBody(label: String, event: AgentEvent.Permission): String {
    val reason = event.reason?.trim()?.takeIf { it.isNotEmpty() } ?: return label
    val text = if (reason.length > 120) reason.take(119).trimEnd() + "…" else reason
    return "$label: $text"
}

suspend fun alertBody(event: AgentEvent): String = when (event) {
    is AgentEvent.Permission -> alertBody(getString(alertText(event)), event)
    is AgentEvent.TurnDone -> event.excerpt
}
suspend fun publicAlertText(): String = getString(Res.string.notify_public)
suspend fun batchAlertText(count: Int): String = getPluralString(Res.plurals.notify_batch, count, count)

fun alertSubtitle(event: AgentEvent, multipleServers: Boolean): String? =
    listOfNotNull(
        event.session.project?.substringAfterLast('/'),
        serverLabel(event.session.key.origin).takeIf { multipleServers },
    ).joinToString(" · ").ifEmpty { null }
