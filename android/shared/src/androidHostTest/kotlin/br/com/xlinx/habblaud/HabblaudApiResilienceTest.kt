package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ApiRequests
import br.com.xlinx.habblaud.data.RedirectException
import br.com.xlinx.habblaud.data.httpClient
import br.com.xlinx.habblaud.data.parseJsonObject
import br.com.xlinx.habblaud.data.retryAfterMillis
import br.com.xlinx.habblaud.data.sseReadIdleMs
import io.ktor.client.plugins.sse.SSEClientException
import io.ktor.client.plugins.sse.sse
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.OutgoingContent
import io.ktor.http.path
import io.ktor.http.toHttpDate
import io.ktor.http.withCharset
import io.ktor.util.date.GMTDate
import io.ktor.util.date.getTimeMillis
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.IOException
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class HabblaudApiResilienceTest {
    private suspend fun getWithSingleRetry(url: String): String = httpClient().use { client ->
        var received = false
        suspend fun attempt(): String = client.prepareGet(url).execute { response ->
            received = true
            if (response.status.value in 300..399) throw RedirectException()
            response.bodyAsText()
        }
        try {
            attempt()
        } catch (e: IOException) {
            if (received) throw e
            attempt()
        }
    }

    @Test fun getFailingBeforeHeadersRetriesOnceAndSucceeds() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            server.start()
            val body = getWithSingleRetry(server.url("/api/access").toString())
            assertEquals("ok", body)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun getFailingAfterHeadersDoesNotRetry() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("x".repeat(16_384))
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("should-not-hit"))
            server.start()
            var failed = false
            try {
                getWithSingleRetry(server.url("/api/access").toString())
            } catch (_: IOException) {
                failed = true
            }
            assertTrue("Expected IOException after headers", failed)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun postNeverReplaysEvenWhenFailingBeforeHeaders() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(MockResponse().setResponseCode(200).setBody("duplicate"))
            server.start()
            val payload = """{"text":"hello"}""".encodeToByteArray()
            httpClient().use { client ->
                var failed = false
                try {
                    client.preparePost(server.url("/api/messages").toString()) {
                        setBody(object : OutgoingContent.WriteChannelContent() {
                            override val contentType = ContentType.Application.Json.withCharset(Charsets.UTF_8)
                            override val contentLength = payload.size.toLong()
                            override suspend fun writeTo(channel: ByteWriteChannel) {
                                channel.writeFully(payload)
                            }
                        })
                    }.execute { it.bodyAsText() }
                } catch (_: IOException) {
                    failed = true
                }
                assertTrue("Expected IOException on disconnected POST", failed)
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test fun redirectIsNotFollowedAndRaisesRedirectException() = runBlocking {
        MockWebServer().use { destination ->
            MockWebServer().use { source ->
                destination.start()
                source.enqueue(
                    MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", destination.url("/api/access").toString()),
                )
                source.start()
                var threwRedirect = false
                try {
                    getWithSingleRetry(source.url("/api/access").toString())
                } catch (_: RedirectException) {
                    threwRedirect = true
                }
                assertTrue(threwRedirect)
                assertEquals(1, source.requestCount)
                assertNull(destination.takeRequest(100, TimeUnit.MILLISECONDS))
            }
        }
    }

    @Test fun apiRequestsCancelsActiveCallsExceptTriggeringResponse() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.enqueue(MockResponse().setResponseCode(401))
            server.start()
            val client = httpClient()
            val requests = ApiRequests(client)
            try {
                val slowCancelled = CompletableDeferred<Boolean>()
                val slowJob = launch {
                    try {
                        client.get(server.url("/api/slow").toString())
                        slowCancelled.complete(false)
                    } catch (_: CancellationException) {
                        slowCancelled.complete(true)
                    }
                }
                withTimeout(5_000) { while (server.requestCount < 1) kotlinx.coroutines.delay(10) }
                client.prepareGet(server.url("/api/check").toString()).execute { response ->
                    assertEquals(401, response.status.value)
                    requests.cancelCalls(includeDownloads = true, except = response)
                    assertEquals(401, response.status.value)
                }
                assertTrue(withTimeout(5_000) { slowCancelled.await() })
                slowJob.join()
            } finally {
                requests.close()
            }
        }
    }

    @Test fun parseJsonObjectRejectsHtmlAndMalformedPayloadsWithIOException() {
        val badBodies = listOf(
            "<html><body>Captive portal</body></html>",
            "",
            "{invalid",
            "[1,2,3]",
            "\"plain string\"",
        )
        for (body in badBodies) {
            var caught: Throwable? = null
            try {
                parseJsonObject(body)
            } catch (e: Throwable) {
                caught = e
            }
            assertTrue("Expected IOException for body='$body', got $caught", caught is IOException)
        }
        val parsed = parseJsonObject("""{"ok":true,"summary":"Tudo certo"}""")
        assertEquals("Tudo certo", parsed["summary"]?.jsonPrimitive?.content)
    }

    @Test fun retryAfterMillisHandlesSecondsDatesInvalidAndClamp() {
        assertEquals(0L, retryAfterMillis(null))
        assertEquals(0L, retryAfterMillis(""))
        assertEquals(0L, retryAfterMillis("not-a-date"))
        assertEquals(0L, retryAfterMillis("-5"))
        assertEquals(0L, retryAfterMillis("0"))
        assertEquals(12_000L, retryAfterMillis("12"))
        assertEquals(86_400_000L, retryAfterMillis("999999"))

        val pastDate = GMTDate(getTimeMillis() - 60_000).toHttpDate()
        assertEquals(0L, retryAfterMillis(pastDate))

        val futureDate = GMTDate(getTimeMillis() + 30_000).toHttpDate()
        val futureMs = retryAfterMillis(futureDate)
        assertTrue("Expected ~30s, got $futureMs", futureMs in 20_000L..35_000L)

        val farFutureDate = GMTDate(getTimeMillis() + 200_000_000).toHttpDate()
        assertEquals(86_400_000L, retryAfterMillis(farFutureDate))
    }

    @Test fun boundedSseIdleTimeoutClosesStreamEarly() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader(HttpHeaders.ContentType, "text/event-stream")
                    .setBody(": hi\n\n: never-arrives\n\n")
                    .throttleBody(6, 10, TimeUnit.SECONDS),
            )
            server.start()
            httpClient().use { client ->
                val startedAt = System.nanoTime()
                var root: Throwable? = null
                try {
                    withTimeout(3_000) {
                        client.sse(request = {
                            url.apply {
                                val target = server.url("/api/stream?view=reader")
                                protocol = io.ktor.http.URLProtocol.HTTP
                                host = target.host
                                port = target.port
                                path("api", "stream")
                                parameters.append("view", "reader")
                            }
                            attributes.put(sseReadIdleMs, 200L)
                        }) {
                            incoming.collect {}
                        }
                    }
                } catch (e: SSEClientException) {
                    root = generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is IOException }
                } catch (e: IOException) {
                    root = e
                }
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
                assertTrue("Expected idle timeout well before 10s throttle, elapsed=${elapsedMs}ms", elapsedMs in 150L..2_000L)
                if (root != null) {
                    assertTrue("Expected 'SSE idle timeout', got ${root.message}", root.message?.contains("SSE idle timeout") == true)
                }
            }
        }
    }
}
