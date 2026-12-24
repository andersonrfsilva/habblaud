package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.*
import kotlinx.coroutines.*
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import org.junit.After
import java.util.concurrent.CountDownLatch
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class MessageSendTest {
    private val clients = mutableListOf<HttpClient>()
    @After fun closeClients() { clients.forEach { it.close() } }
    private class MemoryStore : MessageStore {
        val items = mutableMapOf<SessionKey, MessageLocalState>()
        override suspend fun message(key: SessionKey) = items[key] ?: MessageLocalState()
        override suspend fun updateMessage(key: SessionKey, update: (MessageLocalState) -> MessageLocalState): MessageLocalState = update(message(key)).also { items[key] = it }
    }
    private val a = SessionKey("https://example.test", "omp", "a", "one")
    private val b = SessionKey("https://example.test", "omp", "a", "two")
    private suspend fun waitFor(predicate: () -> Boolean) = withTimeout(6000) { while (!predicate()) delay(10) }
    private fun controller(scope: CoroutineScope, store: MemoryStore, server: MockWebServer, idempotencySupported: () -> Boolean = { false }, changed: () -> Unit = {}): MessageController {
        val client = httpClient().also { clients += it }
        return MessageController({ path, body ->
            val response = client.request(server.url(path).toString()) {
                if (body != null) {
                    method = HttpMethod.Post
                    val bytes = body.encodeToByteArray()
                    setBody(object : OutgoingContent.WriteChannelContent() {
                        override val contentType = ContentType.Application.Json
                        override val contentLength = bytes.size.toLong()
                        override suspend fun writeTo(channel: ByteWriteChannel) { channel.writeFully(bytes) }
                    })
                }
            }
            val text = response.bodyAsText()
            if (response.status.value !in 200..299) throw apiError(response.status.value, response.headers["Retry-After"], text)
            text
        }, store, scope, { _, _ -> true }, changed, {}, idempotencySupported = idempotencySupported)
    }

    private suspend fun open(c: MessageController, key: SessionKey) { c.start(); c.open(key); waitFor { !c.state.value.loading } }

    @Test fun slashUsesOnlyControlAndClearsOnlyTheDeliveredDraft() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val c = controller(this, MemoryStore(), server)
            val catalog = listOf(Skill("run", command = true), Skill("review"))
            fun submit() = c.slash("agent", catalog, c.state.value.draft)
            open(c, a.copy(provider = "commandcode"))
            c.edit("/run"); submit()
            open(c, a)
            for (text in listOf("/review", "/run\nnext", "Use skill://review\n/run", "/run/path")) {
                c.edit(text); submit()
            }
            c.edit("/run", listOf(Attachment("uri", "file", "text/plain", 1L, false))); submit()
            assertNull(c.state.value.commandResult)
            c.edit("/run a b", emptyList())
            server.enqueue(MockResponse().setBody("""{"id":"cmd","status":"delivered"}"""))
            submit(); submit()
            waitFor { c.state.value.commandResult?.status == "sent" }
            assertEquals("", c.state.value.draft.text)
            val request = server.takeRequest()
            assertEquals("/api/messages/control", request.path)
            assertEquals("""{"agentId":"agent","slash":"/run a b","expectedSessionId":"one"}""", request.body.readUtf8())
            c.edit("/run ")
            server.enqueue(MockResponse().setBody("""{"id":"cmd2","status":"failed"}"""))
            submit()
            waitFor { c.state.value.commandResult?.status == "failed" }
            assertEquals("/run ", c.state.value.draft.text)
            server.enqueue(MockResponse().setBody("""{"id":"cmd3","status":"delivered"}"""))
            submit(); c.edit("outro pedido")
            waitFor { c.state.value.commandResult?.status == "sent" }
            assertEquals("outro pedido", c.state.value.draft.text)
            assertEquals(3, server.requestCount)
            c.stop()
        }
    }

    @Test fun acceptedIsNotDeliveredAndNewDraftSurvives() = runBlocking {
        val server = MockWebServer(); server.start()
        val store = MemoryStore()
        try {
            server.enqueue(MockResponse().setBody("{\"id\":\"m1\",\"status\":\"queued\"}").setBodyDelay(300, java.util.concurrent.TimeUnit.MILLISECONDS))
            val c = controller(this, store, server); open(c, a)
            c.edit(text = "primeiro"); c.send("agent"); waitFor { server.requestCount == 1 }
            c.edit(text = "seguinte")
            waitFor { c.state.value.operation?.id == "m1" }
            assertEquals("queued", c.state.value.operation?.status)
            assertEquals("seguinte", c.state.value.draft.text)
            val body = server.takeRequest().body.readUtf8()
            assertTrue(body.contains("\"expectedSessionId\":\"one\""))
            assertTrue(body.contains("\"deliverAs\":\"aside\""))
            c.stop()
        } finally { server.shutdown() }
    }
    @Test fun nonOmpMessagesOmitDeliverAs() = runBlocking {
        for (provider in listOf("claude", "codex")) {
            val server = MockWebServer(); server.start()
            try {
                server.enqueue(MockResponse().setBody("{\"id\":\"m1\",\"status\":\"queued\"}"))
                val key = a.copy(provider = provider)
                val c = controller(this, MemoryStore(), server); open(c, key)
                c.edit(text = "pedido"); c.send("agent")
                waitFor { c.state.value.operation?.id == "m1" }
                val body = server.takeRequest().body.readUtf8()
                assertTrue(body.contains("\"expectedSessionId\":\"one\""))
                assertFalse(body.contains("\"deliverAs\""))
                c.stop()
            } finally { server.shutdown() }
        }
    }
    @Test fun ambiguousFailureAndRestartNeverResendWithoutConfirmation() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val c = controller(this, store, server); open(c, a); c.edit(text = "pedido"); c.send("agent")
            waitFor { c.state.value.operation?.status == "unknown" && !c.state.value.sending }
            assertEquals(1, server.requestCount); c.stop()
            val restored = controller(this, store, server); open(restored, a)
            assertEquals("pedido", restored.state.value.draft.text)
            assertTrue(restored.state.value.showUnknownOperation)
            restored.edit(text = "pedido") // Uma edição sem mudança não libera o reenvio.
            restored.send("agent"); assertEquals("confirm", restored.state.value.error)
            assertEquals(1, server.requestCount)
            server.enqueue(MockResponse().setBody("{\"id\":\"m2\",\"status\":\"delivered\"}"))
            restored.send("agent", confirmed = true)
            waitFor { restored.state.value.operation?.id == "m2" }
            assertEquals(2, server.requestCount); restored.stop()
        } finally { server.shutdown() }
    }
    @Test fun documentAndCloseSendsFollowUpWithoutConsumingDraft() = runBlocking {
        val server = MockWebServer(); server.start()
        val c = controller(this, MemoryStore(), server)
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            open(c, a); c.edit(text = "rascunho"); c.documentAndClose("agent")
            waitFor { c.state.value.operation?.status == "unknown" && !c.state.value.sending }
            assertTrue(c.state.value.showUnknownOperation)
            assertFalse(c.state.value.needsResendConfirmation)
            c.documentAndClose("agent")
            assertEquals("confirm-close", c.state.value.error)
            assertEquals(1, server.requestCount)
            server.enqueue(MockResponse().setBody("{\"id\":\"doc\",\"status\":\"delivered\"}"))
            c.documentAndClose("agent", confirmed = true)
            waitFor { c.state.value.operation?.id == "doc" }
            assertFalse(c.state.value.showUnknownOperation)
            assertEquals("rascunho", c.state.value.draft.text)
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("/api/messages", request.path)
                val body = request.body.readUtf8()
                assertTrue(body.contains("\"expectedSessionId\":\"one\""))
                assertTrue(body.contains("\"deliverAs\":\"followUp\""))
                assertTrue(body.contains("\"text\":\"Documente o que fizemos nesta sessão seguindo skill://documentar-para-encerrar. Mantenha a sessão aberta para eu encerrar manualmente.\""))
                assertFalse(body.contains("rascunho"))
            }
        } finally { c.stop(); server.shutdown() }
    }
    @Test fun olderPollDoesNotClearUncertainSend() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        val c = controller(this, store, server)
        try {
            server.enqueue(MockResponse().setBody("{\"id\":\"opA\",\"status\":\"queued\"}"))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            repeat(2) { server.enqueue(MockResponse().setBody("{\"status\":\"queued\"}")) }
            open(c, a); c.edit(text = "A"); c.send("agent")
            waitFor { c.state.value.operation?.id == "opA" && !c.state.value.sending }
            c.edit(text = "B"); c.send("agent")
            waitFor { c.state.value.operation?.status == "unknown" && !c.state.value.sending }

            // A second GET proves the first poll response was processed.
            waitFor { server.requestCount == 4 }
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("POST", request.method)
                assertEquals("/api/messages", request.path)
            }
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("GET", request.method)
                assertEquals("/api/messages/opA", request.path)
            }
            assertEquals("unknown", c.state.value.operation?.status)
            c.send("agent")
            assertEquals("confirm", c.state.value.error)
            assertFalse(c.state.value.sending)
            assertEquals(4, server.requestCount)
        } finally { c.stop(); server.shutdown() }
    }
    @Test fun missingStatusIsUnknownNotFailure() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        try {
            server.enqueue(MockResponse().setBody("{\"id\":\"m1\",\"status\":\"queued\"}"))
            server.enqueue(MockResponse().setResponseCode(404))
            val c = controller(this, store, server); open(c, a); c.edit(text = "pedido"); c.send("agent")
            waitFor { c.state.value.operation?.status == "unknown" && c.state.value.operation?.id == "m1" }
            assertEquals(2, server.requestCount)
            c.edit(text = "outro pedido")
            assertFalse(c.state.value.showUnknownOperation)
            server.enqueue(MockResponse().setBody("{\"id\":\"m2\",\"status\":\"delivered\"}"))
            c.send("agent")
            waitFor { c.state.value.operation?.id == "m2" }
            assertEquals(3, server.requestCount)
            c.stop()
        } finally { server.shutdown() }
    }
    @Test fun sessionConflictPreservesDraftAndClosesConversation() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore(); var changed = false
        try {
            server.enqueue(MockResponse().setResponseCode(409).setBody("{\"code\":\"session_changed\"}"))
            val c = controller(this, store, server) { changed = true }; open(c, a); c.edit(text = "pedido"); c.send("agent")
            waitFor { changed }
            assertEquals("pedido", store.message(a).draft.text)
            assertNull(store.message(a).operation); assertEquals(1, server.requestCount); c.stop()
        } finally { server.shutdown() }
    }
    @Test fun staleConflictDoesNotCloseAnotherConversation() = runBlocking {
        val releaseResponse = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                releaseResponse.await()
                return MockResponse().setResponseCode(409).setBody("{\"code\":\"session_changed\"}")
            }
        }
        server.start()
        var changed = 0
        val c = controller(this, MemoryStore(), server) { changed++ }
        try {
            open(c, a); c.edit(text = "pedido"); c.send("agent")
            waitFor { server.requestCount == 1 }
            open(c, b)
            val pending = coroutineContext.job.children.toList()
            releaseResponse.countDown()
            withTimeout(6000) { pending.joinAll() }
            assertEquals(0, changed)
            assertEquals(b, c.state.value.key)
        } finally { releaseResponse.countDown(); c.stop(); server.shutdown() }
    }
    @Test fun uncertainStopRequiresExplicitConfirmationAfterRestart() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val c = controller(this, store, server); open(c, a); c.interrupt("agent")
            waitFor { c.state.value.controlError == "unknown" }
            assertEquals(1, server.requestCount); c.stop()
            val restored = controller(this, store, server); open(restored, a)
            assertEquals("unknown", restored.state.value.control?.status)
            restored.interrupt("agent")
            assertEquals("confirm", restored.state.value.controlError)
            assertEquals(1, server.requestCount)
            restored.dismissControlConfirmation()
            assertNull(restored.state.value.controlError)
            restored.interrupt("agent")
            server.enqueue(MockResponse().setBody("{\"id\":\"stop2\",\"status\":\"queued\"}"))
            restored.interrupt("agent", confirmed = true)
            waitFor { restored.state.value.control?.id == "stop2" }
            restored.interrupt("agent", confirmed = true)
            assertEquals(2, server.requestCount)
            val first = server.takeRequest()
            val second = server.takeRequest()
            assertEquals("/api/messages/control", first.path)
            assertTrue(second.body.readUtf8().contains("\"expectedSessionId\":\"one\""))
            restored.stop()
        } finally { server.shutdown() }
    }
    @Test fun expiredStopStatusAlsoRequiresConfirmation() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        try {
            server.enqueue(MockResponse().setBody("{\"id\":\"stop1\",\"status\":\"queued\"}"))
            server.enqueue(MockResponse().setResponseCode(404))
            val c = controller(this, store, server); open(c, a); c.interrupt("agent")
            waitFor { c.state.value.control?.id == "stop1" }
            waitFor { c.state.value.control?.id == "stop1" && c.state.value.control?.status == "unknown" }
            c.interrupt("agent")
            assertEquals("confirm", c.state.value.controlError)
            assertEquals(2, server.requestCount)
            c.stop()
        } finally { server.shutdown() }
    }
    @Test fun draftsRemainIsolatedAndUtf16Limited() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        try {
            val c = controller(this, store, server); open(c, a); c.edit(text = "A"); c.open(b); waitFor { !c.state.value.loading }
            c.edit(text = "B"); c.open(a); waitFor { !c.state.value.loading }; assertEquals("A", c.state.value.draft.text)
            c.edit(text = "😀".repeat(10001)); assertEquals("A", c.state.value.draft.text)
            c.stop()
            val restored = controller(this, store, server); open(restored, b); assertEquals("B", restored.state.value.draft.text); restored.stop()
        } finally { server.shutdown() }
    }
    @Test fun acceptedOperationRecoversAfterProcessDiesBeforeDraftClear() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        try {
            store.items[a] = MessageLocalState(MessageDraft("pedido", 7), MessageOperation("m1", "delivered", 7))
            val restored = controller(this, store, server); open(restored, a)
            assertEquals("", restored.state.value.draft.text)
            assertEquals("delivered", restored.state.value.operation?.status)
            assertEquals(0, server.requestCount); restored.stop()
        } finally { server.shutdown() }
    }
    @Test fun zeroClawExactDeliveryBodiesNormalizeAsideWithoutChangingPreference() = runBlocking {
        for ((preference, expected) in listOf("steer" to "steer", "followUp" to "followUp", "aside" to "followUp", "invalid" to "followUp")) {
            val server = MockWebServer(); server.start()
            try {
                server.enqueue(MockResponse().setBody("{\"id\":\"zc\",\"status\":\"delivered\"}"))
                val c = controller(this, MemoryStore(), server); open(c, a.copy(provider = "zeroclaw"))
                c.deliverAs = preference; c.edit(text = "pedido"); c.send("agent")
                waitFor { c.state.value.operation?.status == "delivered" }
                val request = server.takeRequest()
                assertEquals("/api/messages", request.path)
                assertEquals("{\"agentId\":\"agent\",\"text\":\"pedido\",\"expectedSessionId\":\"one\",\"deliverAs\":\"$expected\"}", request.body.readUtf8())
                assertEquals(preference, c.deliverAs); c.stop()
            } finally { server.shutdown() }
        }
    }

    @Test fun zeroClawExactStopAndNewNeverSendOmpOnlyCommands() = runBlocking {
        val server = MockWebServer(); server.start()
        try {
            val c = controller(this, MemoryStore(), server); open(c, a.copy(provider = "zeroclaw"))
            c.shake("agent"); c.setModel("agent", "model"); c.setThinking("agent", "high")
            assertEquals(0, server.requestCount)
            server.enqueue(MockResponse().setBody("{\"id\":\"stop\",\"status\":\"delivered\"}"))
            c.interrupt("agent"); waitFor { c.state.value.control?.id == "stop" }
            assertEquals("{\"agentId\":\"agent\",\"stop\":true,\"expectedSessionId\":\"one\"}", server.takeRequest().body.readUtf8())
            c.edit(text = "rascunho antigo")
            server.enqueue(MockResponse().setBody("{\"id\":\"new\",\"status\":\"delivered\"}"))
            c.newSession("agent"); waitFor { c.state.value.control?.id == "new" }
            val request = server.takeRequest()
            assertEquals("/api/messages/control", request.path)
            assertEquals("{\"agentId\":\"agent\",\"command\":\"new\",\"expectedSessionId\":\"one\"}", request.body.readUtf8())
            assertEquals("rascunho antigo", c.state.value.draft.text); c.stop()
        } finally { server.shutdown() }
    }

    @Test fun zeroClawConflictKeepsDraftAndNeverReplays() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore(); var changed = false
        val key = a.copy(provider = "zeroclaw")
        try {
            server.enqueue(MockResponse().setResponseCode(409).setBody("{\"code\":\"session_changed\"}"))
            val c = controller(this, store, server) { changed = true }; open(c, key)
            c.edit(text = "rascunho"); c.newSession("agent")
            waitFor { changed }
            assertEquals("rascunho", store.message(key).draft.text)
            c.stop(); c.start(); waitFor { !c.state.value.loading }
            assertEquals(1, server.requestCount); c.stop()
        } finally { server.shutdown() }
    }

    @Test fun zeroClawLostNewResponseDoesNotReplayAfterRestart() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        val key = a.copy(provider = "zeroclaw")
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val c = controller(this, store, server); open(c, key); c.newSession("agent")
            waitFor { c.state.value.controlError == "unknown" }; c.stop()
            val restored = controller(this, store, server); open(restored, key)
            restored.newSession("agent")
            assertEquals("confirm", restored.state.value.controlError)
            assertEquals(1, server.requestCount); restored.stop()
        } finally { server.shutdown() }
    }

    @Test fun zeroClawControlResponseStaysWithOriginalSessionDuringSwitch() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        val first = a.copy(provider = "zeroclaw"); val second = b.copy(provider = "zeroclaw")
        try {
            server.enqueue(MockResponse().setBody("{\"id\":\"new\",\"status\":\"delivered\"}").setBodyDelay(300, java.util.concurrent.TimeUnit.MILLISECONDS))
            val c = controller(this, store, server); open(c, first); c.edit(text = "A"); c.newSession("agent")
            waitFor { server.requestCount == 1 }
            c.open(second); waitFor { !c.state.value.loading }; c.edit(text = "B")
            waitFor { store.items[first]?.control?.id == "new" }
            assertEquals(second, c.state.value.key); assertNull(c.state.value.control)
            assertEquals("B", c.state.value.draft.text)
            assertEquals("A", store.message(first).draft.text)
            assertEquals(1, server.requestCount); c.stop()
        } finally { server.shutdown() }
    }

    @Test fun zeroClawLostMessageResponseNeverReplaysOnReconnect() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        val key = a.copy(provider = "zeroclaw")
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val c = controller(this, store, server); open(c, key); c.edit(text = "pedido"); c.send("agent")
            waitFor { c.state.value.operation?.status == "unknown" && !c.state.value.sending }; c.stop()
            val restored = controller(this, store, server); open(restored, key)
            assertEquals("pedido", restored.state.value.draft.text)
            restored.send("agent")
            assertEquals("confirm", restored.state.value.error)
            assertEquals(1, server.requestCount); restored.stop()
        } finally { server.shutdown() }
    }

    @Test fun commandCodeSendsDeliveryModesAndOnlyDeliveredControls() = runBlocking {
        val key = a.copy(provider = "commandcode")
        for ((preference, expected) in listOf("steer" to "steer", "followUp" to "followUp", "aside" to "followUp")) {
            val server = MockWebServer(); server.start()
            try {
                server.enqueue(MockResponse().setBody("{\"id\":\"cc\",\"status\":\"delivered\"}"))
                val c = controller(this, MemoryStore(), server); open(c, key)
                c.deliverAs = preference; c.edit(text = "pedido"); c.send("agent")
                waitFor { c.state.value.operation?.status == "delivered" }
                assertEquals("{\"agentId\":\"agent\",\"text\":\"pedido\",\"expectedSessionId\":\"one\",\"deliverAs\":\"$expected\"}", server.takeRequest().body.readUtf8())
                c.stop()
            } finally { server.shutdown() }
        }
        val server = MockWebServer(); server.start()
        try {
            val c = controller(this, MemoryStore(), server); open(c, key)
            c.shake("agent"); c.newSession("agent")
            assertEquals(0, server.requestCount)
            for ((kind, call) in listOf<Pair<String, () -> Unit>>(
                "{\"agentId\":\"agent\",\"model\":\"anthropic/claude-sonnet\",\"expectedSessionId\":\"one\"}" to { c.setModel("agent", "anthropic/claude-sonnet") },
                "{\"agentId\":\"agent\",\"thinking\":\"xhigh\",\"expectedSessionId\":\"one\"}" to { c.setThinking("agent", "xhigh") },
                "{\"agentId\":\"agent\",\"command\":\"compact\",\"expectedSessionId\":\"one\"}" to { c.compact("agent") },
            )) {
                server.enqueue(MockResponse().setBody("{\"id\":\"cmd\",\"status\":\"delivered\"}"))
                call(); waitFor { c.state.value.commandResult?.status == "sent" }
                val request = server.takeRequest()
                assertEquals("/api/messages/control", request.path)
                assertEquals(kind, request.body.readUtf8())
                c.dismissCommandResult()
            }
            server.enqueue(MockResponse().setBody("{\"id\":\"stop\",\"status\":\"delivered\"}"))
            c.interrupt("agent"); waitFor { c.state.value.control?.id == "stop" }
            assertEquals("{\"agentId\":\"agent\",\"stop\":true,\"expectedSessionId\":\"one\"}", server.takeRequest().body.readUtf8())
            c.stop()
        } finally { server.shutdown() }
    }

    @Test fun eligibleOscillatingDuringUploadSetsSendErrorNotAttachment() = runBlocking {
        val server = MockWebServer(); server.start()
        val store = MemoryStore()
        var isEligible = true
        val uploadCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val c = MessageController(
            request = { _, _ -> """{"id":"m1","status":"queued"}""" },
            store = store,
            scope = this,
            eligible = { _, _ -> isEligible },
            changed = {},
            unauthorized = {},
            upload = { _, _, _ ->
                if (uploadCalls.incrementAndGet() == 1) {
                    isEligible = false
                    """{"id":"u1"}"""
                } else """{"id":"u2"}"""
            },
            attachmentBody = { _, _ ->
                AttachmentBody(1L, {
                    object : AttachmentSource {
                        private var sent = false
                        override fun read(buffer: ByteArray): Int = if (sent) -1 else { sent = true; buffer[0] = 1; 1 }
                        override fun close() {}
                    }
                })
            },
        )
        try {
            open(c, a)
            val files = listOf(
                Attachment("content://test/1", "one.txt", "text/plain", 1L, true),
                Attachment("content://test/2", "two.txt", "text/plain", 1L, true),
            )
            c.edit(text = "com anexo", files = files)
            c.send("agent")
            waitFor { !c.state.value.sending }
            assertEquals("send", c.state.value.error)
            assertEquals(1, uploadCalls.get())
            assertEquals(0, server.requestCount)
            c.stop()
        } finally { server.shutdown() }
    }

    @Test fun ompControlToleratesTransient503DuringPoll() = runBlocking {
        val server = MockWebServer(); server.start()
        val c = controller(this, MemoryStore(), server)
        try {
            server.enqueue(MockResponse().setBody("""{"id":"cmd1","status":"queued"}"""))
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setBody("""{"id":"cmd1","status":"delivered"}"""))
            open(c, a)
            c.shake("agent")
            waitFor { c.state.value.commandResult?.status == "sent" }
            assertEquals(3, server.requestCount)
            c.stop()
        } finally { server.shutdown() }
    }

    @Test fun idempotentRetryReusesClientRequestIdWithoutConfirmation() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val c = controller(this, store, server, idempotencySupported = { true })
            open(c, a); c.edit(text = "pedido"); c.send("agent")
            waitFor { c.state.value.operation?.status == "unknown" && !c.state.value.sending }
            assertEquals(1, server.requestCount)
            val firstBody = server.takeRequest().body.readUtf8()
            val firstId = Regex(""""clientRequestId":"([A-Za-z0-9_-]{1,64})"""").find(firstBody)?.groupValues?.get(1)
            assertNotNull("Expected clientRequestId in $firstBody", firstId)

            server.enqueue(MockResponse().setBody("""{"id":"m1","status":"queued"}"""))
            c.send("agent")
            waitFor { c.state.value.operation?.id == "m1" && !c.state.value.sending }
            assertEquals(2, server.requestCount)
            assertNull(c.state.value.error)
            val secondBody = server.takeRequest().body.readUtf8()
            val secondId = Regex(""""clientRequestId":"([A-Za-z0-9_-]{1,64})"""").find(secondBody)?.groupValues?.get(1)
            assertEquals(firstId, secondId)
            c.stop()
        } finally { server.shutdown() }
    }

    @Test fun idempotencyFalseOmitsClientRequestIdAndRequiresConfirmation() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val c = controller(this, store, server, idempotencySupported = { false })
            open(c, a); c.edit(text = "pedido"); c.send("agent")
            waitFor { c.state.value.operation?.status == "unknown" && !c.state.value.sending }
            val firstBody = server.takeRequest().body.readUtf8()
            assertFalse(firstBody.contains("clientRequestId"))

            c.send("agent")
            assertEquals("confirm", c.state.value.error)
            assertEquals(1, server.requestCount)

            server.enqueue(MockResponse().setBody("""{"id":"m2","status":"delivered"}"""))
            c.send("agent", confirmed = true)
            waitFor { c.state.value.operation?.id == "m2" }
            val secondBody = server.takeRequest().body.readUtf8()
            assertFalse(secondBody.contains("clientRequestId"))
            c.stop()
        } finally { server.shutdown() }
    }

    @Test fun idempotentUnknownAfterRestartStillRequiresConfirmation() = runBlocking {
        val server = MockWebServer(); server.start(); val store = MemoryStore()
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val c = controller(this, store, server, idempotencySupported = { true })
            open(c, a); c.edit(text = "pedido"); c.send("agent")
            waitFor { c.state.value.operation?.status == "unknown" && !c.state.value.sending }
            val firstId = Regex(""""clientRequestId":"([A-Za-z0-9_-]{1,64})"""").find(server.takeRequest().body.readUtf8())?.groupValues?.get(1)
            assertNotNull(firstId)
            c.stop()

            val restored = controller(this, store, server, idempotencySupported = { true })
            open(restored, a)
            restored.send("agent")
            assertEquals("confirm", restored.state.value.error)
            assertEquals(1, server.requestCount)

            server.enqueue(MockResponse().setBody("""{"id":"m2","status":"queued"}"""))
            restored.send("agent", confirmed = true)
            waitFor { restored.state.value.operation?.id == "m2" }
            val secondId = Regex(""""clientRequestId":"([A-Za-z0-9_-]{1,64})"""").find(server.takeRequest().body.readUtf8())?.groupValues?.get(1)
            assertNotNull(secondId)
            assertNotEquals(firstId, secondId)
            restored.stop()
        } finally { server.shutdown() }
    }
}
