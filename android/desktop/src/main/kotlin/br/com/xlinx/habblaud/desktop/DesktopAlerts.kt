package br.com.xlinx.habblaud.desktop

import br.com.xlinx.habblaud.data.AgentEvent
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.alertSubtitle
import br.com.xlinx.habblaud.data.alertBody
import br.com.xlinx.habblaud.data.watchAlerts
import br.com.xlinx.habblaud.pendingSession
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DesktopAlerts(private val focused: () -> Boolean, private val bringToFront: () -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val watcherLock = Mutex()
    private val unavailableReported = AtomicBoolean()
    private val mac = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)

    fun setEnabled(on: Boolean) {
        job?.cancel()
        job = if (on) scope.launch { watcherLock.withLock {
            var multiple = false
            coroutineScope {
                val waiting = linkedMapOf<SessionKey, AgentEvent>()
                val active = mutableMapOf<SessionKey, Pair<AgentEvent, Job>>()
                fun drain() {
                    while (isActive && active.size < 3) {
                        val ready = waiting.values.asSequence().filter { it.session.key !in active }
                        // Reserva a terceira vaga para pedidos de permissão.
                        val event = ready.firstOrNull { it is AgentEvent.Permission }
                            ?: ready.firstOrNull()?.takeIf { active.size < 2 }
                            ?: break
                        val key = event.session.key
                        waiting.remove(key)
                        val notification = launch(start = CoroutineStart.LAZY) { show(event, multiple) }
                        active[key] = event to notification
                        notification.invokeOnCompletion {
                            synchronized(waiting) { active.remove(key); drain() }
                        }
                        notification.start()
                    }
                }
                watchAlerts(LocalStateStore(), onServers = { multiple = it > 1 }, notify = { event ->
                    if (mac) launch { show(event, multiple) }
                    else synchronized(waiting) {
                        val key = event.session.key
                        val current = active[key]?.first
                        val repeated = when (event) {
                            is AgentEvent.Permission -> current is AgentEvent.Permission &&
                                current.wait == event.wait && current.requestId == event.requestId
                            is AgentEvent.TurnDone -> current == event || waiting[key] is AgentEvent.Permission
                        }
                        if (!repeated) {
                            waiting[key] = event
                            if (event is AgentEvent.Permission) active[key]?.second?.cancel()
                            drain()
                        }
                    }
                }, withdraw = { key -> synchronized(waiting) { waiting.remove(key) } })
            }
        } } else null
    }

    private suspend fun show(event: AgentEvent, multiple: Boolean) {
        if (withContext(Dispatchers.Main) { focused() }) return
        val title = event.session.characterName ?: event.session.title
        val text = alertBody(event) + (alertSubtitle(event, multiple)?.let { " · $it" } ?: "")
        val arguments = if (mac) listOf("osascript", "-e", "on run argv", "-e",
            "display notification (item 2 of argv) with title (item 1 of argv)", "-e", "end run", title, text)
        else listOf("notify-send", "--app-name=Zaplaud", "--action=open=Abrir", "--wait", "--", title, text)
        try {
            val process = ProcessBuilder(arguments).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            val action = try {
                withTimeoutOrNull(30_000) {
                    runInterruptible { process.waitFor() }
                    process.inputStream.bufferedReader().use { it.readText().trim() }
                }
            } finally {
                if (process.isAlive) process.destroyForcibly().waitFor()
            }
            if (!mac && action == "open") withContext(Dispatchers.Main) {
                pendingSession.value = event.session.key
                bringToFront()
            }
        } catch (error: IOException) {
            if (unavailableReported.compareAndSet(false, true)) {
                System.err.println("Zaplaud: ${arguments.first()} indisponível: ${error.message}")
            }
        }
    }

    fun close() { scope.cancel() }
}
