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
import java.util.concurrent.atomic.AtomicInteger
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
                "/api/stream" -> 200 to "event: snapshot\ndata: {\n\nevent: marks\ndata: {}\n\nevent: snapshot\ndata: {\"agents\":[]}\n\n"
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

    @Test
    fun startOpensSseEvenWhenCastFails() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val closeStream = CountDownLatch(1)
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
                    "/api/sessions/recent" -> {
                        val bytes = """{"sessions":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/cast" -> exchange.sendResponseHeaders(500, -1)
                    "/api/stream" -> {
                        exchange.responseHeaders.set("Content-Type", "text/event-stream")
                        exchange.sendResponseHeaders(200, 0)
                        exchange.responseBody.write("event: snapshot\ndata: {\"agents\":[]}\n\n".encodeToByteArray())
                        exchange.responseBody.flush()
                        closeStream.await()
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
            withTimeout(5_000) {
                controller.start()
                val ready = controller.state.first { it.snapshotReady }
                assertTrue(ready.accessReady)
                assertEquals("connected", ready.connection)
            }
        } finally {
            closeStream.countDown()
            scope.cancel()
            api.close()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun reloadSessionsBeforeAccessKeepsRecentAndAccessReadyFalse(): Unit = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val releaseAccess = CountDownLatch(1)
        val accessCalls = AtomicInteger(0)
        val recentCalls = AtomicInteger(0)
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use {
                when (exchange.requestURI.path) {
                    "/api/access" -> {
                        accessCalls.incrementAndGet()
                        releaseAccess.await()
                        val bytes = """{"terminal":true}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/snapshot" -> {
                        val bytes = """{"agents":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/sessions/recent" -> {
                        recentCalls.incrementAndGet()
                        val bytes = """{"sessions":[{"account":"a","sessionId":"r1","title":"Recent"}]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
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
            withTimeout(5_000) {
                val repoField = ReadingController::class.java.getDeclaredField("repository").apply { isAccessible = true }
                val repository = repoField.get(controller) as SessionRepository
                controller.start()
                // Wait until /api/access is in-flight (blocked on releaseAccess)
                while (accessCalls.get() == 0) kotlinx.coroutines.delay(10)
                assertFalse(controller.state.value.accessReady)
                assertFalse(repository.accessLoaded)
                controller.reloadSessions()
                assertFalse(controller.state.value.accessReady)
                assertFalse(repository.accessLoaded)
                assertEquals(0, recentCalls.get())
            }
        } finally {
            releaseAccess.countDown()
            scope.cancel()
            api.close()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun sseJsonParseErrorSetsNetworkAndKeepsConversationAlive() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val sendAppend = CountDownLatch(1)
        val closeStreams = CountDownLatch(1)
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use {
                when (exchange.requestURI.path) {
                    "/api/access" -> {
                        val bytes = """{"terminal":true}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/sessions/recent" -> {
                        val bytes = """{"sessions":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/cast" -> {
                        val bytes = """{"members":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/stream" -> {
                        exchange.responseHeaders.set("Content-Type", "text/event-stream")
                        exchange.sendResponseHeaders(200, 0)
                        exchange.responseBody.write("event: snapshot\ndata: {\"agents\":[]}\n\n".encodeToByteArray())
                        exchange.responseBody.flush()
                        closeStreams.await()
                    }
                    "/api/sessions/account/s1/terminal" -> {
                        exchange.responseHeaders.set("Content-Type", "text/event-stream")
                        exchange.sendResponseHeaders(200, 0)
                        fun event(type: String, body: String) {
                            exchange.responseBody.write("event: $type\ndata: $body\n\n".encodeToByteArray())
                            exchange.responseBody.flush()
                        }
                        event("init", """{"entries":[{"id":"one","kind":"assistant","text":"Um","at":1}]}""")
                        event("append", """{invalid-json""")
                        sendAppend.await()
                        event("append", """[{"id":"two","kind":"assistant","text":"Dois","at":2}]""")
                        closeStreams.await()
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
            withTimeout(5_000) {
                val item = SessionItem(SessionKey(origin, "claude", "account", "s1"), null, "Sessão", null, null, null)
                controller.start()
                controller.state.first { it.snapshotReady }
                controller.open(item)
                val errored = controller.state.first { it.readingError != null }
                assertEquals("network", errored.readingError)
                sendAppend.countDown()
                val updated = controller.state.first { it.entries.any { entry -> entry.id == "two" } }
                assertEquals(listOf("one", "two"), updated.entries.map { it.id })
            }
        } finally {
            sendAppend.countDown()
            closeStreams.countDown()
            scope.cancel()
            api.close()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun legacyInitTransientSnapshotFailureKeepsConversationOpen() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val closeStreams = CountDownLatch(1)
        val snapshotCalls = AtomicInteger(0)
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use {
                when (exchange.requestURI.path) {
                    "/api/access" -> {
                        val bytes = """{"terminal":true}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/sessions/recent" -> {
                        val bytes = """{"sessions":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/cast" -> {
                        val bytes = """{"members":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/snapshot" -> {
                        snapshotCalls.incrementAndGet()
                        exchange.sendResponseHeaders(503, -1)
                    }
                    "/api/stream" -> {
                        exchange.responseHeaders.set("Content-Type", "text/event-stream")
                        exchange.sendResponseHeaders(200, 0)
                        exchange.responseBody.write("""event: snapshot${"\n"}data: {"agents":[{"kind":"main","id":"a1","account":"account","sessionId":"s1","status":"idle"}]}${"\n\n"}""".encodeToByteArray())
                        exchange.responseBody.flush()
                        closeStreams.await()
                    }
                    "/api/agents/a1/terminal" -> {
                        exchange.responseHeaders.set("Content-Type", "text/event-stream")
                        exchange.sendResponseHeaders(200, 0)
                        // Legacy init without "session" field triggers /api/snapshot check
                        exchange.responseBody.write("""event: init${"\n"}data: {"entries":[{"id":"one","kind":"assistant","text":"Um","at":1}]}${"\n\n"}""".encodeToByteArray())
                        exchange.responseBody.flush()
                        closeStreams.await()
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
            withTimeout(12_000) {
                val key = SessionKey(origin, "claude", "account", "s1")
                controller.start()
                val ready = controller.state.first { it.snapshotReady }
                val item = ready.sessions.single { it.key == key }
                controller.open(item)
                val failed = controller.state.first { it.readingError == "network" }
                assertEquals(key, failed.selected?.key)
                assertTrue(snapshotCalls.get() >= 3)
            }
        } finally {
            closeStreams.countDown()
            scope.cancel()
            api.close()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun stopAndStartPreservesInMemoryEntriesAndResumesWithAnchor() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val queries = mutableListOf<String?>()
        val closeStreams = CountDownLatch(1)
        val streamNum = AtomicInteger(0)
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use {
                when (exchange.requestURI.path) {
                    "/api/access" -> {
                        val bytes = """{"terminal":true}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/sessions/recent" -> {
                        val bytes = """{"sessions":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/cast" -> {
                        val bytes = """{"members":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/stream" -> {
                        exchange.responseHeaders.set("Content-Type", "text/event-stream")
                        exchange.sendResponseHeaders(200, 0)
                        exchange.responseBody.write("event: snapshot\ndata: {\"agents\":[]}\n\n".encodeToByteArray())
                        exchange.responseBody.flush()
                        if (streamNum.incrementAndGet() >= 2) closeStreams.await()
                    }
                    "/api/sessions/account/s1/terminal" -> {
                        synchronized(queries) { queries.add(exchange.requestURI.rawQuery) }
                        exchange.responseHeaders.set("Content-Type", "text/event-stream")
                        exchange.sendResponseHeaders(200, 0)
                        val body = if (exchange.requestURI.rawQuery == null) {
                            """event: init${"\n"}data: {"entries":[{"id":"one","kind":"assistant","text":"Um","at":1}]}${"\n\n"}"""
                        } else {
                            """event: init${"\n"}data: {"after":"one","entries":[{"id":"two","kind":"assistant","text":"Dois","at":2}]}${"\n\n"}"""
                        }
                        exchange.responseBody.write(body.encodeToByteArray())
                        exchange.responseBody.flush()
                        closeStreams.await()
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
            withTimeout(5_000) {
                val item = SessionItem(SessionKey(origin, "claude", "account", "s1"), null, "Sessão", null, null, null)
                controller.start()
                controller.state.first { it.snapshotReady }
                controller.open(item)
                controller.state.first { it.entries.any { entry -> entry.id == "one" } }

                controller.stop()
                assertEquals(listOf("one"), controller.state.value.entries.map { it.id })

                controller.start()
                val resumed = controller.state.first { it.entries.any { entry -> entry.id == "two" } }
                assertEquals(listOf("one", "two"), resumed.entries.map { it.id })
                assertEquals(listOf(null, "after=one&at=1"), synchronized(queries) { queries.toList() })
            }
        } finally {
            closeStreams.countDown()
            scope.cancel()
            api.close()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun startHydratesCachedSessionsReadOnlyBeforeFirstServerResponse() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val releaseAccess = CountDownLatch(1)
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use {
                when (exchange.requestURI.path) {
                    "/api/access" -> {
                        releaseAccess.await()
                        val bytes = """{"terminal":true}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    else -> exchange.sendResponseHeaders(404, -1)
                }
            }
        }
        server.start()
        val origin = "http://127.0.0.1:${server.address.port}"
        val store = LocalStateStore()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val api = HabblaudApi(origin)
        try {
            withTimeout(5_000) {
                store.addServer(origin)
                val key = SessionKey(origin, "claude", "account", "cached-1")
                store.setCachedSessions(
                    origin,
                    listOf(
                        SessionItem(
                            key = key,
                            agentId = "agent-live",
                            title = "Sessão em cache",
                            project = "/tmp/proj",
                            status = "working",
                            activity = null,
                            permission = true,
                            canMessage = true,
                            permissionId = "perm-1",
                            lastAt = 123L,
                            characterName = "Ana",
                        )
                    ),
                )
                val controller = ReadingController(api, store, scope) {}
                controller.start()
                val hydrated = controller.state.first { it.sessions.isNotEmpty() }
                assertFalse(hydrated.snapshotReady)
                val item = hydrated.sessions.single()
                assertEquals(key, item.key)
                assertNull(item.agentId)
                assertFalse(item.canMessage)
                assertFalse(item.permission)
                assertNull(item.permissionId)
                assertEquals("Sessão em cache", item.title)
                assertEquals("/tmp/proj", item.project)
                assertEquals("Ana", item.characterName)
                assertEquals(123L, item.lastAt)
            }
        } finally {
            releaseAccess.countDown()
            scope.cancel()
            api.close()
            store.removeServer(origin)
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun reconnectingEventSetsConnectionWithoutNetworkError() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val disconnectStream = CountDownLatch(1)
        val streamNum = AtomicInteger(0)
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use {
                when (exchange.requestURI.path) {
                    "/api/access" -> {
                        val bytes = """{"terminal":true}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/sessions/recent" -> {
                        val bytes = """{"sessions":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/cast" -> {
                        val bytes = """{"members":[]}""".encodeToByteArray()
                        exchange.responseHeaders.set("Content-Type", "application/json")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes)
                    }
                    "/api/stream" -> {
                        if (streamNum.incrementAndGet() == 1) {
                            exchange.responseHeaders.set("Content-Type", "text/event-stream")
                            exchange.sendResponseHeaders(200, 0)
                            exchange.responseBody.write("event: snapshot\ndata: {\"agents\":[]}\n\n".encodeToByteArray())
                            exchange.responseBody.flush()
                            disconnectStream.await()
                        } else {
                            exchange.sendResponseHeaders(500, -1)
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
                controller.start()
                controller.state.first { it.connection == "connected" && it.snapshotReady }
                disconnectStream.countDown()
                val reconnecting = controller.state.first { it.connection == "reconnecting" }
                assertNull(reconnecting.error)
            }
        } finally {
            disconnectStream.countDown()
            scope.cancel()
            api.close()
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
