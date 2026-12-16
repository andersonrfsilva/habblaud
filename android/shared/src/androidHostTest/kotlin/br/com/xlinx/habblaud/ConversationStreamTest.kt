package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ConversationRepository
import br.com.xlinx.habblaud.data.FAILURES_BEFORE_NOTICE
import br.com.xlinx.habblaud.data.StreamEvent
import br.com.xlinx.habblaud.data.httpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.plugins.sse.SSECapability
import io.ktor.client.plugins.sse.SSESession
import io.ktor.client.request.HttpResponseData
import io.ktor.sse.ServerSentEvent
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.fullPath
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.client.plugins.sse.SSE
import org.junit.After
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class ConversationStreamTest {
    private val clients = mutableListOf<HttpClient>()
    private fun client() = httpClient().also { clients += it }
    @After fun closeClients() { clients.forEach { it.close() } }
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun onlyStableConnectionResetsRetryDelayAndFailures() = runTest {
        var requests = 0
        val engine = object : MockEngine(MockEngineConfig().apply {
            dispatcher = StandardTestDispatcher(testScheduler)
            addHandler {
                val attempt = ++requests
                when (attempt) {
                    1, 5, 6 -> respond("", HttpStatusCode.InternalServerError)
                    2, 3, 4 -> {
                        val duration = when (attempt) {
                            2 -> 1_000L
                            3 -> 14_999L
                            else -> 15_000L
                        }
                        val response = respond("", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/event-stream"))
                        HttpResponseData(
                            response.statusCode, response.requestTime, response.headers, response.version,
                            object : SSESession {
                                override val coroutineContext = response.callContext
                                override val incoming = flow {
                                    delay(500)
                                    emit(ServerSentEvent(data = "snapshot-$attempt", event = "snapshot"))
                                    delay(duration - 500)
                                }
                            },
                            response.callContext,
                        )
                    }
                    7 -> respond("", HttpStatusCode.NotFound)
                    else -> error("Unexpected stream request $requests")
                }
            }
        }) {
            // MockEngine does not adapt byte channels into SSE sessions.
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) {
            install(SSE) { maxReconnectionAttempts = 0 }
        }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        val events = mutableListOf<Pair<Long, StreamEvent>>()
        val disconnects = mutableListOf<Long>()
        repo.stream({ "/api/stream" }, testScheduler.timeSource, onDisconnect = { disconnects += currentTime }).collect { event ->
            events += currentTime to event
        }
        assertEquals(
            listOf(
                2_000L to StreamEvent.Connected,
                2_500L to StreamEvent.Data("snapshot", "snapshot-2", firstConnection = true),
                7_000L to StreamEvent.Connected,
                7_500L to StreamEvent.Data("snapshot", "snapshot-3", firstConnection = false),
                21_999L to StreamEvent.Failure(null),
                29_999L to StreamEvent.Connected,
                30_499L to StreamEvent.Data("snapshot", "snapshot-4", firstConnection = false),
                50_999L to StreamEvent.Failure(500),
                58_999L to StreamEvent.Failure(404),
            ),
            events,
        )
        assertEquals(listOf(0L, 3_000L, 21_999L, 44_999L, 46_999L, 50_999L, 58_999L), disconnects)
        assertEquals(7, requests)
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
                    HttpResponseData(response.statusCode, response.requestTime, response.headers, response.version,
                        object : SSESession {
                            override val coroutineContext = response.callContext
                            override val incoming = flow { emit(ServerSentEvent(data = paths.size.toString(), event = "append")) }
                        }, response.callContext)
                }
            }
        }) {
            override val supportedCapabilities = super.supportedCapabilities + SSECapability
        }
        val client = HttpClient(engine) { install(SSE) { maxReconnectionAttempts = 0 } }.also { clients += it }
        val repo = ConversationRepository("https://example.test", { client }, {})
        var cursor = "cached"
        repo.stream({ "/api/agents/a/terminal?after=$cursor&at=1" }, testScheduler.timeSource).collect {
            if (it is StreamEvent.Data) cursor = it.data
        }
        assertEquals(listOf("/api/agents/a/terminal?after=cached&at=1", "/api/agents/a/terminal?after=1&at=1", "/api/agents/a/terminal?after=2&at=1"), paths)
    }

    @Test fun transientFailuresBecomeNoticeOnlyOnTheThirdInARow() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            repeat(FAILURES_BEFORE_NOTICE) { server.enqueue(MockResponse().setResponseCode(500)) }
            val client = client()
            val repo = ConversationRepository(server.url("/").toString().removeSuffix("/"), { client }, {})
            val first = withTimeout(15000) { repo.stream("/api/stream").first { it is StreamEvent.Failure } as StreamEvent.Failure }
            assertEquals(500, first.status)
            assertEquals(FAILURES_BEFORE_NOTICE, server.requestCount)
        } finally { server.shutdown() }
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

    @Test fun truncatedNotFoundStopsWithoutRetry() = truncatedResponse(404, terminal = true)

    @Test fun truncatedServerErrorBecomesNoticeOnThirdFailure() = truncatedResponse(500, terminal = false)

    @Suppress("DEPRECATION")
    private fun truncatedResponse(status: Int, terminal: Boolean) = runBlocking {
        MockWebServer().use { server ->
            repeat(FAILURES_BEFORE_NOTICE) {
                server.enqueue(MockResponse().setResponseCode(status).setBody("x".repeat(8192))
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            }
            val client = client()
            var unauthorized = false
            val repo = ConversationRepository(server.url("/").toString().removeSuffix("/"), { client }, { unauthorized = true })
            val stream = repo.stream("/api/stream").onEach { event ->
                assertEquals(StreamEvent.Failure(status), event)
                assertEquals(status == 401, unauthorized)
                assertEquals(if (terminal) 1 else FAILURES_BEFORE_NOTICE, server.requestCount)
            }
            withTimeout(15000) {
                if (terminal) assertEquals(listOf(StreamEvent.Failure(status)), stream.toList())
                else assertEquals(StreamEvent.Failure(status), stream.first())
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test fun disconnectBeforeHeadersRetriesAsNetworkFailure() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(500))
            repeat(FAILURES_BEFORE_NOTICE - 1) {
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            }
            val client = client()
            val repo = ConversationRepository(server.url("/").toString().removeSuffix("/"), { client }, {})
            val first = withTimeout(15000) { repo.stream("/api/stream").first() }
            assertEquals(StreamEvent.Failure(null), first)
            assertEquals(FAILURES_BEFORE_NOTICE, server.requestCount)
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
