package br.com.xlinx.habblaud.data

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadingControllerTest {
    @Test
    fun closeReleasesHistoryAndReopenRestoresIt() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val uri = exchange.requestURI
            val (status, body) = when (uri.path) {
                "/api/access" -> 200 to """{"terminal":true}"""
                "/api/sessions/recent" -> 200 to """{"sessions":[]}"""
                "/api/cast" -> 200 to """{"members":[]}"""
                "/api/stream" -> 200 to "event: snapshot\ndata: {}\n\n"
                "/api/sessions/account/session/terminal" -> when (uri.rawQuery) {
                    null -> 200 to "event: init\ndata: {\"entries\":[{\"id\":\"one\",\"kind\":\"assistant\",\"text\":\"Primeira\",\"at\":1}]}\n\n"
                    "after=one&at=1" -> 200 to "event: init\ndata: {\"after\":\"one\",\"entries\":[{\"id\":\"two\",\"kind\":\"assistant\",\"text\":\"Segunda\",\"at\":2}]}\n\n"
                    else -> 404 to ""
                }
                else -> 404 to ""
            }
            exchange.responseHeaders.set("Content-Type", if (body.startsWith("event:")) "text/event-stream" else "application/json")
            val bytes = body.encodeToByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val origin = "http://127.0.0.1:${server.address.port}"
        val store = LocalStateStore()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val api = HabblaudApi(origin)
        try {
            withTimeout(5_000) {
                store.addServer(origin)
                val key = SessionKey(origin, "claude", "account", "session")
                val item = SessionItem(key, null, "Sessão", null, null, null)
                val draft = MessageDraft("Rascunho", revision = 1)
                store.updateMessage(key) { it.copy(draft = draft) }
                val controller = ReadingController(api, store, scope) {}
                val history = ReadingController::class.java.getDeclaredField("conversation").let {
                    it.isAccessible = true
                    it.get(controller) as ConversationState
                }
                controller.start()
                controller.state.first { it.snapshotReady }
                controller.open(item)
                val initial = controller.state.first { it.entries.any { entry -> entry.id == "one" } }.entries.single()
                assertEquals(listOf(initial), history.snapshot())
                val position = ReadingPosition(entryId = initial.id, offset = 12, following = false)
                controller.position(key, position)

                controller.close()
                assertTrue(history.snapshot().isEmpty())
                assertTrue(controller.state.value.entries.isEmpty())
                assertNull(controller.state.value.selected)
                assertEquals(position, controller.readingPosition())

                controller.open(item)
                val reopened = controller.state.first { it.entries.any { entry -> entry.id == "two" } }
                assertEquals(listOf(initial.id, "two"), reopened.entries.map { it.id })
                assertEquals(position, reopened.reading.position)
                assertEquals(key, reopened.selected?.key)
                assertEquals(draft, controller.messages.state.first { it.key == key && !it.loading }.draft)
            }
        } finally {
            scope.cancel()
            api.close()
            server.stop(0)
            store.removeServer(origin)
        }
    }
}
