package br.com.xlinx.habblaud.data

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadingControllerTest {
    @Test
    fun liveWaitsForNewInitAfterQuietDisconnect() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val disconnect = CountDownLatch(1)
        val sendInit = CountDownLatch(1)
        val closeReader = CountDownLatch(1)
        val reconnected = CompletableDeferred<Unit>()
        val init = """"agentId":"a","session":{"account":"account","provider":"omp","sessionId":"s"}"""
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use {
                when (exchange.requestURI.path) {
                    "/api/access" -> {
                        val bytes = """{"terminal":true,"messages":true,"messageSessionGuard":true}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/stream", "/api/agents/a/terminal" -> {
                        exchange.responseHeaders.set("Content-Type", "text/event-stream")
                        exchange.sendResponseHeaders(200, 0)
                        fun event(type: String, body: String) {
                            exchange.responseBody.write("event: $type\ndata: $body\n\n".encodeToByteArray())
                            exchange.responseBody.flush()
                        }
                        when {
                            exchange.requestURI.path == "/api/stream" -> {
                                event("snapshot", """{"agents":{}}""")
                                event("snapshot", """{"agents":[{"kind":"main","id":"a","provider":"omp","account":"account","sessionId":"s","status":"idle","canMessage":true}]}""")
                                closeReader.await()
                            }
                            exchange.requestURI.rawQuery == "live=1" -> {
                                event("init", """{$init,"entries":[{"id":"one","at":1,"kind":"assistant","text":"Um"}]}""")
                                disconnect.await()
                            }
                            else -> {
                                event("append", """[{"id":"invalid","at":2,"kind":"assistant","text":"Antes do init"}]""")
                                reconnected.complete(Unit)
                                sendInit.await()
                                event("init", """{$init,"after":"one","entries":[{"id":"two","at":3,"kind":"assistant","text":"Dois"}]}""")
                                closeReader.await()
                            }
                        }
                    }
                    else -> exchange.sendResponseHeaders(404, -1)
                }
            }
        }
        server.start()
        val origin = "http://127.0.0.1:${server.address.port}"
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val api = HabblaudApi(origin)
        val controller = ReadingController(api, LocalStateStore(), scope) {}
        try {
            withTimeout(8_000) {
                val key = SessionKey(origin, "omp", "account", "s")
                controller.startLive(SessionItem(key, "a", "Sessão", null, "idle", null, canMessage = true))
                controller.liveReady.first { it }
                disconnect.countDown()
                controller.liveReady.first { !it }
                // A primeira falha ainda não aparece como erro no leitor.
                assertNull(controller.state.value.readingError)
                reconnected.await()
                assertFalse(controller.liveReady.value)
                sendInit.countDown()
                controller.liveReady.first { it }
                assertEquals(listOf("one", "two"), controller.state.value.entries.map { it.id })
            }
        } finally {
            scope.cancel()
            api.close()
            disconnect.countDown()
            sendInit.countDown()
            closeReader.countDown()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun closeReleasesHistoryAndReopenRestoresIt() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val uri = exchange.requestURI
            val (status, body) = when (uri.path) {
                "/api/access" -> 200 to """{"terminal":true}"""
                "/api/sessions/recent" -> 200 to """{"sessions":[]}"""
                "/api/cast" -> 200 to """{"members":[]}"""
                "/api/stream" -> 200 to "event: snapshot\ndata: {\n\nevent: marks\ndata: {}\n\nevent: snapshot\ndata: {}\n\n"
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
