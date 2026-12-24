package br.com.xlinx.habblaud.data

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlertWatcherHostTest {
    private data class ResponseSpec(
        val status: Int = 200,
        val reason: String = when (status) {
            200 -> "OK"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            else -> "Error"
        },
        val contentType: String = "text/event-stream",
        val body: String = "",
    )

    private class TestSseServer : AutoCloseable {
        private val socket = ServerSocket(0)
        private val queue = LinkedBlockingQueue<ResponseSpec>()
        private val activeSockets = CopyOnWriteArrayList<Socket>()
        val paths = CopyOnWriteArrayList<String>()
        val requestCount = AtomicInteger(0)
        @Volatile private var closed = false
        val origin: String get() = "http://127.0.0.1:${socket.localPort}"

        private val acceptor = thread(isDaemon = true, name = "test-sse-server-${socket.localPort}") {
            while (!closed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                activeSockets += client
                thread(isDaemon = true) { handle(client) }
            }
        }

        fun enqueue(response: ResponseSpec) {
            queue.add(response)
        }

        private fun handle(client: Socket) {
            client.use {
                try {
                    val input = BufferedInputStream(it.getInputStream())
                    val line = readLine(input) ?: return
                    val path = line.split(' ').getOrNull(1).orEmpty()
                    while (true) {
                        val header = readLine(input) ?: break
                        if (header.isEmpty()) break
                    }
                    paths += path
                    requestCount.incrementAndGet()
                    val spec = queue.poll() ?: ResponseSpec(status = 401)
                    val bytes = spec.body.toByteArray(Charsets.UTF_8)
                    val out = it.getOutputStream()
                    val headers = buildString {
                        append("HTTP/1.1 ${spec.status} ${spec.reason}\r\n")
                        append("Content-Type: ${spec.contentType}\r\n")
                        append("Content-Length: ${bytes.size}\r\n")
                        append("Connection: close\r\n")
                        append("\r\n")
                    }
                    out.write(headers.toByteArray(Charsets.ISO_8859_1))
                    if (bytes.isNotEmpty()) out.write(bytes)
                    out.flush()
                } catch (_: Exception) {
                    // Client disconnected early.
                } finally {
                    activeSockets.remove(it)
                }
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val sb = StringBuilder()
            while (true) {
                val ch = input.read()
                if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
                if (ch == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(ch.toChar())
            }
        }

        override fun close() {
            closed = true
            runCatching { socket.close() }
            activeSockets.forEach { runCatching { it.close() } }
            acceptor.join(1_000)
        }
    }

    @Test fun firstSnapshotIsBaselineOnly() {
        assertTrue(watch(stream(snapshot(permission = true))).isEmpty())
    }

    @Test fun permissionAppearingNotifies() {
        assertPermission(watch(stream(snapshot(permission = false) + snapshot(permission = true))))
    }

    @Test fun changeDuringReconnectNotifies() {
        assertPermission(watch(stream(snapshot(permission = false)), stream(snapshot(permission = true))))
    }

    @Test fun onlyTypedFinalReplyNotifiesWhileIdle() {
        fun notice(fields: String) = "event: notice\ndata: " +
            """{"kind":"done","agentId":"agent"$fields}""" + "\n\n"

        val response = snapshot(permission = false, status = "working") +
            notice(""","excerpt":"Mensagem intermediária"""") +
            snapshot(permission = false, status = "idle") +
            notice("") +
            notice(""","interrupted":true,"excerpt":"Resposta interrompida"""") +
            notice(""","excerpt":"Resposta final"""")
        val events = watch(stream(response))
        assertEquals(listOf("Resposta final"), events.map { (it as AgentEvent.TurnDone).excerpt })
    }

    @Test fun compactSnapshotsPreserveQuestionAndWithdrawal() {
        val agent = """"id":"a","kind":"main","provider":"omp","account":"acct","sessionId":"s","name":"Eva","project":"/p""""
        val initial = """{"agents":[{$agent,"status":"working"}]}"""
        val pending = """{"agents":[{$agent,"status":"waiting","permission":{"id":"q","questions":[{}]}}]}"""
        val question = """{"kind":"wait","wait":"question","agentId":"a","requestId":"q"}"""
        val withdrawn = mutableListOf<SessionKey>()
        val response = "event: snapshot\ndata: $initial\n\n" +
            "event: snapshot\ndata: $pending\n\n" +
            "event: notice\ndata: $question\n\n" +
            "event: snapshot\ndata: $initial\n\n"
        val events = watch(stream(response), withdraw = { withdrawn.add(it) })
        val alert = events.single() as AgentEvent.Permission
        assertEquals(WaitKind.Question, alert.wait)
        assertEquals("q", alert.requestId)
        assertEquals("omp", alert.session.key.provider)
        assertEquals("Eva", alert.session.characterName)
        assertEquals("/p", alert.session.project)
        assertEquals(listOf(alert.session.key), withdrawn)
    }

    @Test fun unauthorizedStopsWatching() {
        assertTrue(watch().isEmpty())
    }

    @Test fun forbiddenStopsWatchingWithoutRetry() = runBlocking {
        val store = LocalStateStore()
        store.clear()
        val prevEnabled = store.notificationsEnabled()
        val (prevPerm, prevDone) = store.notifyEvents()
        try {
            TestSseServer().use { server ->
                server.enqueue(ResponseSpec(status = 403, body = ""))
                store.addServer(server.origin)
                store.setNotificationsEnabled(true)
                store.setNotifyEvents(permission = true, done = true)
                val events = mutableListOf<AgentEvent>()
                withTimeout(5_000) { watchAlerts(store, { assertEquals(1, it) }, { events.add(it) }) }
                assertTrue(events.isEmpty())
                assertEquals(1, server.requestCount.get())
                assertEquals(listOf("/api/stream?view=alerts"), server.paths.toList())
            }
        } finally {
            store.clear()
            store.setNotificationsEnabled(prevEnabled)
            store.setNotifyEvents(prevPerm, prevDone)
        }
    }

    @Test fun invalidSnapshotOnOneServerDoesNotStopOtherServer() = runBlocking {
        val store = LocalStateStore()
        store.clear()
        val prevEnabled = store.notificationsEnabled()
        val (prevPerm, prevDone) = store.notifyEvents()
        try {
            TestSseServer().use { broken ->
                TestSseServer().use { healthy ->
                    broken.enqueue(stream("event: snapshot\ndata: <html>broken proxy</html>\n\n"))
                    healthy.enqueue(stream(snapshot(permission = false) + snapshot(permission = true)))
                    healthy.enqueue(ResponseSpec(status = 401))
                    store.addServer(broken.origin)
                    store.addServer(healthy.origin)
                    store.setNotificationsEnabled(true)
                    store.setNotifyEvents(permission = true, done = true)
                    val events = CopyOnWriteArrayList<AgentEvent>()
                    val watcher = launch {
                        watchAlerts(store, { assertEquals(2, it) }, { events.add(it) })
                    }
                    try {
                        withTimeout(10_000) {
                            while (events.isEmpty() || broken.requestCount.get() == 0) delay(20)
                        }
                        val event = events.single() as AgentEvent.Permission
                        assertEquals(healthy.origin, event.session.key.origin)
                        assertEquals("approval", event.session.permissionId)
                    } finally {
                        watcher.cancelAndJoin()
                    }
                }
            }
        } finally {
            store.clear()
            store.setNotificationsEnabled(prevEnabled)
            store.setNotifyEvents(prevPerm, prevDone)
        }
    }

    private fun watch(vararg responses: ResponseSpec, withdraw: (SessionKey) -> Unit = {}): List<AgentEvent> = runBlocking {
        val store = LocalStateStore()
        store.clear()
        val prevEnabled = store.notificationsEnabled()
        val (prevPerm, prevDone) = store.notifyEvents()
        try {
            TestSseServer().use { server ->
                responses.forEach(server::enqueue)
                server.enqueue(ResponseSpec(status = 401))
                store.addServer(server.origin)
                store.setNotificationsEnabled(true)
                store.setNotifyEvents(permission = true, done = true)
                val events = mutableListOf<AgentEvent>()
                withTimeout(20_000) { watchAlerts(store, { assertEquals(1, it) }, { events.add(it) }, withdraw) }
                assertEquals(responses.size + 1, server.requestCount.get())
                assertTrue(server.paths.all { it == "/api/stream?view=alerts" })
                events
            }
        } finally {
            store.clear()
            store.setNotificationsEnabled(prevEnabled)
            store.setNotifyEvents(prevPerm, prevDone)
        }
    }

    private fun assertPermission(events: List<AgentEvent>) {
        assertEquals(1, events.size)
        val event = events.single()
        assertTrue(event is AgentEvent.Permission, "Expected a permission event, got $event")
        assertEquals("agent", event.session.agentId)
        assertEquals("approval", event.session.permissionId)
    }

    private fun snapshot(permission: Boolean, status: String = "idle"): String {
        val approval = if (permission) ""","permission":{"id":"approval"}""" else ""
        return "event: snapshot\ndata: " +
            """{"agents":[{"id":"agent","kind":"main","account":"account","sessionId":"session","status":"$status"$approval}]}""" + "\n\n"
    }

    private fun stream(body: String) = ResponseSpec(status = 200, contentType = "text/event-stream", body = body)
}
