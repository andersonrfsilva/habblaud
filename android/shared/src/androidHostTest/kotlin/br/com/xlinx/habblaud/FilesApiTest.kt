package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import kotlinx.coroutines.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class FilesApiTest {
    @Test fun streamsExactBytesWithProgress() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val bytes = ByteArray(3 * 1024 * 1024) { (it % 251).toByte() }
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val client = httpClient()
            try {
                val result = ByteArrayOutputStream()
                val counts = mutableListOf<Long>()
                client.prepareGet(server.url("/api/files/raw").toString()).execute { response ->
                    streamFileDownload(response, { block, count -> assertTrue(count <= 65536); result.write(block, 0, count) }) { received, total ->
                        assertEquals(bytes.size.toLong(), total)
                        counts += received
                    }
                }
                assertContentEquals(bytes, result.toByteArray())
                assertEquals(0L, counts.first())
                assertEquals(bytes.size.toLong(), counts.last())
                assertTrue(counts.size > 2)
            } finally { client.close() }
        }
    }
    @Test fun deniedResponseNeverWritesBytes() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"terminal desligado"}"""))
            val client = httpClient()
            try {
                val error = assertFailsWith<ApiException> {
                    client.prepareGet(server.url("/api/files/raw").toString()).execute { response ->
                        streamFileDownload(response, { _, _ -> fail("Erro não pode virar arquivo") })
                    }
                }
                assertEquals(403, error.status)
                assertEquals("terminal desligado", error.detail)
            } finally { client.close() }
        }
    }
    @Test fun oversizedErrorsKeepOnlyStatusWithOrWithoutContentLength() = runBlocking {
        MockWebServer().use { server ->
            val body = """{"error":"não mostrar"}""".padEnd(64 * 1024 + 1)
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "5").setBody(body))
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "5").setChunkedBody(body, 1024))
            httpClient().use { client ->
                repeat(2) {
                    val error = assertFailsWith<ApiException> {
                        client.prepareGet(server.url("/download").toString()).execute { response ->
                            streamFileDownload(response, { _, _ -> fail("Erro não pode virar arquivo") })
                        }
                    }
                    assertEquals(429, error.status)
                    assertNull(error.detail)
                    assertNull(error.retryAfter)
                }
            }
        }
    }

    @Test fun foregroundCancellationLeavesDownloadRunning() = runBlocking {
        MockWebServer().use { server ->
            val downloadRequested = CompletableDeferred<Unit>()
            val foregroundRequested = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    (if (request.path == "/foreground") foregroundRequested else downloadRequested).complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    return MockResponse().setBody("arquivo")
                }
            }
            val origin = server.url("/").toString().trimEnd('/')
            val client = httpClient()
            ApiRequests(client).use { requests ->
                withTimeout(5_000) {
                    val output = ByteArrayOutputStream()
                    val download = async {
                        client.downloadDelivery(origin, "a", { bytes, count -> output.write(bytes, 0, count) })
                    }
                    val foreground = async { client.get("$origin/foreground").bodyAsText() }
                    try {
                        downloadRequested.await()
                        foregroundRequested.await()
                        requests.cancelCalls()
                        assertFailsWith<CancellationException> { foreground.await() }
                    } finally { release.countDown() }
                    download.await()
                    assertEquals("arquivo", output.toString(Charsets.UTF_8.name()))
                }
            }
        }
    }

    @Test fun accountCancellationClosesActiveDownloadStream() = runBlocking {
        MockWebServer().use { server ->
            val origin = server.url("/").toString().trimEnd('/')
            val client = httpClient()
            ApiRequests(client).use { requests ->
                for (close in listOf(false, true)) withTimeout(5_000) {
                    // O servidor entrega um byte e mantém a conexão aberta antes de completar o corpo.
                    server.enqueue(MockResponse().setBody("x").setHeader("Content-Length", "2"))
                    val firstByte = CompletableDeferred<Unit>()
                    val download = async {
                        client.downloadDelivery(origin, "a", { _, _ -> firstByte.complete(Unit) })
                    }
                    firstByte.await()
                    if (close) requests.close() else requests.cancelCalls(includeDownloads = true)
                    assertFailsWith<CancellationException> { download.await() }
                }
            }
        }
    }

    @Test fun startupSweepDeletesOnlyOldPreviewTempFiles() {
        val cache = createTempDirectory().toFile()
        try {
            val old = cache.resolve("zaplaud-preview-old.tmp").apply { writeText("prévia") }
            val fresh = cache.resolve("zaplaud-preview-fresh.tmp").apply { writeText("prévia") }
            val unrelated = cache.resolve("unrelated.tmp").apply { writeText("outro") }
            val twoDaysAgo = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)
            assertTrue(old.setLastModified(twoDaysAgo))
            assertTrue(unrelated.setLastModified(twoDaysAgo))
            sweepAndroidPreviews(cache)
            assertFalse(old.exists())
            assertTrue(fresh.isFile)
            assertTrue(unrelated.isFile)
        } finally { cache.deleteRecursively() }
    }

    @Test fun cancellationStopsStreamImmediately() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(1024 * 1024))))
            val client = httpClient()
            try {
                var writes = 0
                val job = launch {
                    client.prepareGet(server.url("/api/files/raw").toString()).execute { response ->
                        streamFileDownload(response, { _, _ -> writes++; currentCoroutineContext().cancel(); yield() })
                    }
                }
                job.join()
                assertTrue(job.isCancelled)
                assertEquals(1, writes)
            } finally { client.close() }
        }
    }
}
