package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.httpClient
import io.ktor.client.HttpClient
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Test
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class AppUpdateTest {
    private val hash = "AB".repeat(32)
    private val bytes = ByteArray(300_000) { (it % 251).toByte() }
    private val release = AppRelease("1.18.30", sha(bytes), bytes.size.toLong())

    private fun sha(value: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }

    private fun answer(latest: String = "1.18.30", sha256: String? = hash, size: String = "10") =
        """{"app":"zaplaud","latest":"$latest","update_available":true,"url":"https://outro.example/x.apk",""" +
            (sha256?.let { """"sha256":"$it",""" } ?: "") + """"size":$size,"filename":"../x.apk"}"""

    private fun online(block: suspend CoroutineScope.(MockWebServer, HttpClient, String) -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            httpClient().use { block(server, it, server.url("/").toString().trimEnd('/')) }
        }
    }

    private fun downloading(block: suspend CoroutineScope.(MockWebServer, HttpClient, String, File) -> Unit) {
        val directory = createTempDirectory().toFile()
        try {
            online { server, client, origin -> block(server, client, origin, directory) }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun comparesVersionsAsNumbers() {
        assertTrue(isNewerVersion("1.18.29", "1.18.28"))
        assertTrue(isNewerVersion("1.18.10", "1.18.9"))
        assertTrue(isNewerVersion("2.0", "1.99.99"))
        assertFalse(isNewerVersion("1.18.28", "1.18.28"))
        assertFalse(isNewerVersion("1.18.27", "1.18.28"))
        assertFalse(isNewerVersion("1.19", "1.19.0"))
        assertFalse(isNewerVersion("1.19.0", "1.19"))
        for (invalid in listOf("", "abc", "2", "2.0-beta", "2.0/../x", "2.0\n", "1.2.3.4.5", "2.1234567890")) {
            assertFalse(isNewerVersion(invalid, "1.0"), invalid)
            assertFalse(isNewerVersion("9.0", invalid), invalid)
        }
    }

    @Test fun checksWithInstalledVersionAndIgnoresAnnouncedUrl() = online { server, client, origin ->
        server.enqueue(MockResponse().setBody(answer()))
        assertEquals(AppRelease("1.18.30", hash.lowercase(), 10), client.checkAppRelease("zaplaud", "1.18.29", origin))
        val url = server.takeRequest().requestUrl!!
        assertEquals("/api/check", url.encodedPath)
        assertEquals("zaplaud", url.queryParameter("app"))
        assertEquals("1.18.29", url.queryParameter("versao"))
    }

    @Test fun olderOrUnpublishedVersionIsNoUpdate() = online { server, client, origin ->
        server.enqueue(MockResponse().setBody(answer(latest = "1.18.28")))
        assertNull(client.checkAppRelease("zaplaud", "1.18.29", origin))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        assertNull(client.checkAppRelease("zaplaud", "1.18.29", origin))
    }

    @Test fun reportsHttpErrors() = online { server, client, origin ->
        server.enqueue(MockResponse().setResponseCode(403).setBody("{}"))
        assertEquals(403, assertFailsWith<ApiException> { client.checkAppRelease("zaplaud", "1.18.29", origin) }.status)
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "42").setBody("{}"))
        val limited = assertFailsWith<ApiException> { client.checkAppRelease("zaplaud", "1.18.29", origin) }
        assertEquals(429, limited.status)
        assertEquals("42", limited.retryAfter)
    }

    @Test fun rejectsInvalidAnswers() = online { server, client, origin ->
        val tooBig = (200L * 1024 * 1024 + 1).toString()
        val bodies = listOf(
            "<html>", answer(sha256 = null), answer(sha256 = "zz".repeat(32)), answer(size = "0"), answer(size = tooBig),
            answer().padEnd(64 * 1024 + 1),
        )
        for (body in bodies) {
            server.enqueue(MockResponse().setChunkedBody(body, 1024))
            assertFailsWith<IOException>(body.take(80)) { client.checkAppRelease("zaplaud", "1.18.29", origin) }
        }
    }

    @Test fun downloadsOnceAndRemovesOlderPackages() = downloading { server, client, origin, directory ->
        val old = directory.resolve("zaplaud-1.18.29.apk").apply { writeText("antigo") }
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        val counts = mutableListOf<Long>()
        val file = client.downloadAppRelease("zaplaud", "apk", release, directory, origin) { counts += it }
        assertEquals(directory.resolve("zaplaud-1.18.30.apk"), file)
        assertContentEquals(bytes, file.readBytes())
        assertEquals(bytes.size.toLong(), counts.last())
        assertFalse(old.exists())
        assertEquals("/api/download/zaplaud/1.18.30", server.takeRequest().path)

        assertEquals(file, client.downloadAppRelease("zaplaud", "apk", release, directory, origin))
        assertEquals(1, server.requestCount)
    }

    @Test fun mismatchedDownloadsLeaveNoFile() = downloading { server, client, origin, directory ->
        val bodies = listOf(bytes.copyOf().also { it[0] = 9 }, bytes + 1, bytes.copyOf(bytes.size - 1))
        for (body in bodies) {
            server.enqueue(MockResponse().setChunkedBody(Buffer().write(body), 8192))
            assertFailsWith<AppReleaseMismatch> { client.downloadAppRelease("zaplaud", "apk", release, directory, origin) }
            assertEquals(emptyList(), directory.list().orEmpty().toList())
        }
    }

    @Test fun cancelledDownloadLeavesNoFile() = downloading { server, client, origin, directory ->
        // O servidor entrega um pedaço e mantém a conexão aberta antes de completar o corpo.
        server.enqueue(MockResponse().setBody("x").setHeader("Content-Length", bytes.size))
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val download = async { client.downloadAppRelease("zaplaud", "apk", release, directory, origin) { if (it > 0) started.complete(Unit) } }
            started.await()
            assertTrue(directory.resolve("zaplaud-1.18.30.apk.part").exists())
            download.cancelAndJoin()
        }
        assertEquals(emptyList(), directory.list().orEmpty().toList())
    }
}
