package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ConversationRepository
import br.com.xlinx.habblaud.data.FAILURES_BEFORE_NOTICE
import br.com.xlinx.habblaud.data.StreamEvent
import br.com.xlinx.habblaud.data.httpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.sse.SSECapability
import io.ktor.client.plugins.sse.SSESession
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.fullPath
import io.ktor.http.headersOf
import io.ktor.sse.ServerSentEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationStreamTest {
    private val clients = mutableListOf<HttpClient>()
    private fun client() = httpClient().also { clients += it }
    @After fun closeClients() { clients.forEach { it.close() } }

    private fun TestScope.sseMockClient(handler: suspend (HttpRequestData, HttpResponseData.() -> Unit) -> HttpResponseData): HttpClient {
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request -> handler(request) {} }
        }) {
            // MockEngine does not adapt byte channels into SSE sessions.
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        return HttpClient(engine) {
            followRedirects = false
            expectSuccess = false
            install(SSE) { maxReconnectionAttempts = 0 }
        }.also { clients += it }
    }

    private fun sseOk(
        base: HttpResponseData,
        events: suspend kotlinx.coroutines.flow.FlowCollector<ServerSentEvent>.() -> Unit,
    ): HttpResponseData = HttpResponseData(
        base.statusCode,
        base.requestTime,
        base.headers,
        base.version,
        object : SSESession {
            override val coroutineContext = base.callContext
            override val incoming = flow(events)
        },
        base.callContext,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun dataEventResetsRetryDelayAndFailures() = runTest {
        var requests = 0
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                when (val attempt = ++requests) {
                    1, 2, 4, 5, 6 -> respond("", HttpStatusCode.InternalServerError)
                    3 -> {
                        val base = respond("", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
                        sseOk(base) {
                            delay(500)
                            emit(ServerSentEvent(data = "snapshot-$attempt", event = "snapshot"))
                            delay(500)
                        }
                    }
                    7 -> respond("", HttpStatusCode.NotFound)
                    else -> error("Unexpected stream request $requests")
                }
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        val events = mutableListOf<Pair<Long, StreamEvent>>()
        val disconnects = mutableListOf<Long>()
        repo.stream(
            path = { "/api/agents/a/terminal" },
            timeSource = testScheduler.timeSource,
            onDisconnect = { disconnects += currentTime },
            terminalOnNotFound = true,
            jitter = { it },
        ).collect { event -> events += currentTime to event }
        assertEquals(
            listOf(
                0L to StreamEvent.Reconnecting(1, 2_000L),
                2_000L to StreamEvent.Reconnecting(2, 4_000L),
                6_000L to StreamEvent.Connected,
                6_500L to StreamEvent.Data("snapshot", "snapshot-3", firstConnection = true),
                7_000L to StreamEvent.Reconnecting(1, 2_000L),
                9_000L to StreamEvent.Reconnecting(2, 4_000L),
                13_000L to StreamEvent.Failure(500),
                21_000L to StreamEvent.Failure(500),
                37_000L to StreamEvent.Failure(404),
            ),
            events,
        )
        assertEquals(listOf(0L, 2_000L, 7_000L, 9_000L, 13_000L, 21_000L, 37_000L), disconnects)
        assertEquals(7, requests)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun stableConnectionWithoutDataResetsRetryDelayAndFailures() = runTest {
        var requests = 0
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                when (++requests) {
                    1, 2, 5 -> respond("", HttpStatusCode.InternalServerError)
                    3 -> {
                        val base = respond("", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
                        sseOk(base) { delay(14_999) }
                    }
                    4 -> {
                        val base = respond("", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
                        sseOk(base) { delay(15_000) }
                    }
                    6 -> respond("", HttpStatusCode.NotFound)
                    else -> error("Unexpected stream request $requests")
                }
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        val events = mutableListOf<Pair<Long, StreamEvent>>()
        val disconnects = mutableListOf<Long>()
        repo.stream(
            path = { "/api/stream" },
            timeSource = testScheduler.timeSource,
            onDisconnect = { disconnects += currentTime },
            terminalOnNotFound = true,
            jitter = { it },
        ).collect { event -> events += currentTime to event }
        assertEquals(
            listOf(
                0L to StreamEvent.Reconnecting(1, 2_000L),
                2_000L to StreamEvent.Reconnecting(2, 4_000L),
                6_000L to StreamEvent.Connected,
                20_999L to StreamEvent.Failure(null),
                28_999L to StreamEvent.Connected,
                43_999L to StreamEvent.Reconnecting(1, 2_000L),
                45_999L to StreamEvent.Reconnecting(2, 4_000L),
                49_999L to StreamEvent.Failure(404),
            ),
            events,
        )
        assertEquals(listOf(0L, 2_000L, 20_999L, 43_999L, 45_999L, 49_999L), disconnects)
        assertEquals(6, requests)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun retryAfterOverridesBackoffFor429And503() = runTest {
        var requests = 0
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                when (++requests) {
                    1 -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "10"))
                    2 -> respond("", HttpStatusCode.ServiceUnavailable, headersOf(HttpHeaders.RetryAfter, "20"))
                    3 -> respond("", HttpStatusCode.InternalServerError)
                    4 -> respond("", HttpStatusCode.Forbidden)
                    else -> error("Unexpected stream request $requests")
                }
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        val events = mutableListOf<Pair<Long, StreamEvent>>()
        val disconnects = mutableListOf<Long>()
        repo.stream(
            path = { "/api/stream?view=reader" },
            timeSource = testScheduler.timeSource,
            onDisconnect = { disconnects += currentTime },
            jitter = { it },
        ).collect { event -> events += currentTime to event }
        assertEquals(listOf(0L, 10_000L, 30_000L, 38_000L), disconnects)
        assertEquals(
            listOf(
                0L to StreamEvent.Reconnecting(1, 10_000L),
                10_000L to StreamEvent.Reconnecting(2, 20_000L),
                30_000L to StreamEvent.Failure(500),
                38_000L to StreamEvent.Failure(403),
            ),
            events,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun redirectIsNotTerminalAndNotFollowed() = runTest {
        val paths = mutableListOf<String>()
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request ->
                paths += request.url.fullPath
                if (paths.size <= 3) {
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://evil.test/login"))
                } else {
                    val base = respond("", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
                    sseOk(base) {
                        emit(ServerSentEvent(data = "ok", event = "snapshot"))
                        delay(100)
                        throw kotlinx.coroutines.CancellationException("done")
                    }
                }
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) {
            followRedirects = false
            install(SSE) { maxReconnectionAttempts = 0 }
        }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        val events = mutableListOf<StreamEvent>()
        val job = launch {
            repo.stream(
                path = { "/api/stream?view=reader" },
                timeSource = testScheduler.timeSource,
                jitter = { it },
            ).collect {
                events += it
                if (it is StreamEvent.Data) throw kotlinx.coroutines.CancellationException("done")
            }
        }
        job.join()
        assertEquals(StreamEvent.Reconnecting(1, 2_000L), events.first())
        assertEquals(StreamEvent.Failure(302), events.first { it is StreamEvent.Failure })
        assertTrue(events.any { it is StreamEvent.Data && it.data == "ok" })
        assertEquals(List(4) { "/api/stream?view=reader" }, paths)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun notFoundIsRetriableOnReaderAndTerminalOnTerminalPath() = runTest {
        var readerCalls = 0
        val readerEngine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                readerCalls++
                if (readerCalls < 3) respond("", HttpStatusCode.NotFound)
                else {
                    val base = respond("", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
                    sseOk(base) { emit(ServerSentEvent(data = "recovered", event = "snapshot")) }
                }
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val readerClient = HttpClient(readerEngine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val readerRepo = ConversationRepository("https://example.test", { readerClient }, {})
        val recovered = readerRepo.stream(
            path = { "/api/stream?view=reader" },
            timeSource = testScheduler.timeSource,
            jitter = { it },
        ).first { it is StreamEvent.Data } as StreamEvent.Data
        assertEquals("recovered", recovered.data)
        assertEquals(3, readerCalls)

        var terminalCalls = 0
        val terminalEngine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                terminalCalls++
                respond("", HttpStatusCode.NotFound)
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val terminalClient = HttpClient(terminalEngine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val terminalRepo = ConversationRepository("https://example.test", { terminalClient }, {})
        val terminalEvents = terminalRepo.stream(
            path = { "/api/agents/a/terminal" },
            timeSource = testScheduler.timeSource,
            jitter = { it },
        ).toList()
        assertEquals(listOf(StreamEvent.Failure(404)), terminalEvents)
        assertEquals(1, terminalCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun unexpectedTransportExceptionBecomesNetworkFailureAndRetries() = runTest {
        var calls = 0
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                calls++
                if (calls <= 3) throw IllegalStateException("unexpected crash")
                val base = respond("", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
                sseOk(base) { emit(ServerSentEvent(data = "ok", event = "snapshot")) }
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        val seen = mutableListOf<StreamEvent>()
        repo.stream(
            path = { "/api/stream?view=reader" },
            timeSource = testScheduler.timeSource,
            jitter = { it },
        ).first {
            seen += it
            it is StreamEvent.Data
        }
        assertEquals(StreamEvent.Reconnecting(1, 2_000L), seen.first())
        assertEquals(StreamEvent.Failure(null), seen.first { it is StreamEvent.Failure })
        assertEquals(4, calls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun resolvesPathAgainAfterEachConnection() = runTest {
        val paths = mutableListOf<String>()
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler { request ->
                paths += request.url.fullPath
                if (paths.size == 3) respond("", HttpStatusCode.NotFound)
                else {
                    val response = respond("", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
                    sseOk(response) { emit(ServerSentEvent(data = paths.size.toString(), event = "append")) }
                }
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        var cursor = "cached"
        repo.stream({ "/api/agents/a/terminal?after=$cursor&at=1" }, testScheduler.timeSource, jitter = { it }).collect {
            if (it is StreamEvent.Data) cursor = it.data
        }
        assertEquals(listOf("/api/agents/a/terminal?after=cached&at=1", "/api/agents/a/terminal?after=1&at=1", "/api/agents/a/terminal?after=2&at=1"), paths)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun transientFailuresBecomeNoticeOnlyOnTheThirdInARow() = runTest {
        var requests = 0
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                requests++
                respond("", HttpStatusCode.InternalServerError)
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        val seen = mutableListOf<StreamEvent>()
        val first = repo.stream({ "/api/stream" }, testScheduler.timeSource, jitter = { it }).first {
            seen += it
            it is StreamEvent.Failure
        } as StreamEvent.Failure
        assertEquals(500, first.status)
        assertEquals(
            listOf(
                StreamEvent.Reconnecting(1, 2_000L),
                StreamEvent.Reconnecting(2, 4_000L),
                StreamEvent.Failure(500),
            ),
            seen,
        )
        assertEquals(FAILURES_BEFORE_NOTICE, requests)
        assertEquals(6_000L, currentTime)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun wakeupInterruptsMaxBackoffAndResetsDelay() = runTest {
        var requests = 0
        val wakeup = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                requests++
                when (requests) {
                    in 1..6 -> respond("", HttpStatusCode.InternalServerError)
                    7 -> respond("", HttpStatusCode.Forbidden)
                    else -> error("Unexpected stream request $requests")
                }
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        val events = mutableListOf<Pair<Long, StreamEvent>>()
        val job = launch {
            repo.stream(
                path = { "/api/stream" },
                timeSource = testScheduler.timeSource,
                jitter = { it },
                wakeup = wakeup,
            ).collect { events += currentTime to it }
        }
        // 1: 0ms (wait 2s), 2: 2s (wait 4s), 3: 6s (wait 8s), 4: 14s (wait 16s), 5: 30s (wait 30s).
        testScheduler.advanceTimeBy(30_000L)
        testScheduler.runCurrent()
        assertEquals(5, requests)
        // Emite wakeup 500ms depois da 5a falha: interrompe o backoff de 30s e zera delayMs para 2s.
        testScheduler.advanceTimeBy(500L)
        testScheduler.runCurrent()
        wakeup.tryEmit(Unit)
        testScheduler.runCurrent()
        assertEquals(6, requests)
        // A 7a falha ocorre após 2s (não 30s) e encerra com 403.
        testScheduler.advanceTimeBy(2_000L)
        testScheduler.runCurrent()
        job.join()
        assertEquals(7, requests)
        assertEquals(
            listOf(
                0L to StreamEvent.Reconnecting(1, 2_000L),
                2_000L to StreamEvent.Reconnecting(2, 4_000L),
                6_000L to StreamEvent.Failure(500),
                14_000L to StreamEvent.Failure(500),
                30_000L to StreamEvent.Failure(500),
                30_500L to StreamEvent.Failure(500),
                32_500L to StreamEvent.Failure(403),
            ),
            events,
        )
    }

    @Test fun parsesMultilineDataAndComments() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(": ping\r\nevent: append\r\ndata: one\r\ndata: two\r\n\r\n"))
            val client = client()
            val repo = ConversationRepository(server.url("/").toString().removeSuffix("/"), { client }, {})
            val event = withTimeout(5000) { repo.stream("/api/stream").first { it is StreamEvent.Data } } as StreamEvent.Data
            assertEquals("append", event.type)
            assertEquals("one\ntwo", event.data)
        } finally { server.shutdown() }
    }

    @Test fun unauthorizedStopsWithoutRetry() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(401))
            var unauthorized = false
            val client = client()
            val repo = ConversationRepository(server.url("/").toString().removeSuffix("/"), { client }, { unauthorized = true })
            val events = withTimeout(5000) { repo.stream("/api/stream").toList() }
            assertTrue(unauthorized)
            assertEquals(401, (events.last() as StreamEvent.Failure).status)
            assertEquals(1, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun truncatedUnauthorizedStopsWithoutRetry() = truncatedResponse(401, terminal = true)

    @Test fun truncatedForbiddenStopsWithoutRetry() = truncatedResponse(403, terminal = true)

    @Test fun truncatedNotFoundStopsWithoutRetry() = truncatedResponse(404, terminal = true, terminalOnNotFound = true)

    @Test fun truncatedServerErrorBecomesNoticeOnThirdFailure() = truncatedResponse(500, terminal = false)

    @Suppress("DEPRECATION")
    private fun truncatedResponse(status: Int, terminal: Boolean, terminalOnNotFound: Boolean? = null) = runBlocking {
        MockWebServer().use { server ->
            repeat(FAILURES_BEFORE_NOTICE) {
                server.enqueue(
                    MockResponse().setResponseCode(status).setBody("x".repeat(8192))
                        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
                )
            }
            val client = client()
            var unauthorized = false
            val repo = ConversationRepository(server.url("/").toString().removeSuffix("/"), { client }, { unauthorized = true })
            val stream = repo.stream(
                path = { "/api/stream" },
                terminalOnNotFound = terminalOnNotFound,
                jitter = { 0L },
            ).onEach { event ->
                if (event is StreamEvent.Failure) {
                    assertEquals(StreamEvent.Failure(status), event)
                    assertEquals(status == 401, unauthorized)
                    assertEquals(if (terminal) 1 else FAILURES_BEFORE_NOTICE, server.requestCount)
                }
            }
            withTimeout(15000) {
                if (terminal) assertEquals(listOf(StreamEvent.Failure(status)), stream.toList())
                else assertEquals(StreamEvent.Failure(status), stream.first { it is StreamEvent.Failure })
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test fun disconnectBeforeHeadersRetriesAsNetworkFailure() = runBlocking {
        MockWebServer().use { server ->
            val seen = java.util.concurrent.atomic.AtomicInteger(0)
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                    if (seen.incrementAndGet() == 1) MockResponse().setResponseCode(500)
                    else MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
            }
            val client = client()
            val repo = ConversationRepository(server.url("/").toString().removeSuffix("/"), { client }, {})
            val first = withTimeout(15000) {
                repo.stream(path = { "/api/stream" }, jitter = { 0L }).first { it is StreamEvent.Failure }
            }
            assertEquals(StreamEvent.Failure(null), first)
            assertTrue("Expected at least $FAILURES_BEFORE_NOTICE requests, got ${server.requestCount}", server.requestCount >= FAILURES_BEFORE_NOTICE)
        }
    }

    @Test fun cancellationStopsCall() = runBlocking {
        val server = MockWebServer()
        server.start()
        val socketClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        val client = HttpClient(OkHttp) {
            engine { preconfigured = socketClient }
            install(SSE) { maxReconnectionAttempts = 0 }
        }
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val repo = ConversationRepository(server.url("/").toString().removeSuffix("/"), { client }, {})
            val job = launch { repo.stream("/api/stream").toList() }
            withTimeout(5000) { while (server.requestCount == 0) delay(10) }
            job.cancelAndJoin()
            withTimeout(5000) { while (socketClient.dispatcher.runningCallsCount() != 0) delay(10) }
        } finally { client.close(); socketClient.dispatcher.cancelAll(); server.shutdown() }
    }
}
