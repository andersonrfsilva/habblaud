package br.com.xlinx.habblaud.data

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionRepositoryResilienceTest {
    @Test
    fun concurrentSnapshotAdvancesRecentGenerationAndKeepsStaleTrue() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        val recentEntered = CompletableDeferred<Unit>()
        val releaseRecent = CountDownLatch(1)
        val recentCalls = AtomicInteger(0)
        server.executor = executor
        server.createContext("/") { exchange ->
            exchange.use {
                val body = when (exchange.requestURI.path) {
                    "/api/access" -> """{"terminal":true,"messages":true,"messageSessionGuard":true,"permissions":true}"""
                    "/api/cast" -> """{"members":[]}"""
                    "/api/sessions/recent" -> {
                        val call = recentCalls.incrementAndGet()
                        if (call == 2) {
                            recentEntered.complete(Unit)
                            releaseRecent.await()
                        }
                        """{"sessions":[]}"""
                    }
                    else -> {
                        exchange.sendResponseHeaders(404, -1)
                        return@use
                    }
                }
                val bytes = body.encodeToByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        server.start()
        val api = HabblaudApi("http://127.0.0.1:${server.address.port}")
        try {
            withTimeout(5_000) {
                val repository = SessionRepository(api)
                repository.refreshAccess()
                repository.refreshRecent()
                assertFalse(repository.recentStale)

                // Add two live sessions A and B, then drop A so recentGeneration advances to 1.
                repository.snapshot("""{"agents":[
                    {"kind":"main","id":"a1","account":"acc","sessionId":"s1","status":"working"},
                    {"kind":"main","id":"a2","account":"acc","sessionId":"s2","status":"working"}
                ]}""")
                repository.snapshot("""{"agents":[
                    {"kind":"main","id":"a2","account":"acc","sessionId":"s2","status":"working"}
                ]}""")
                assertTrue(repository.recentStale)

                // Start refreshRecent (call #2) which captures recentGeneration = 1 and blocks.
                val refreshJob = async { repository.refreshRecent() }
                recentEntered.await()

                // While refreshRecent is in-flight, drop session B so recentGeneration advances to 2.
                repository.snapshot("""{"agents":[]}""")
                releaseRecent.countDown()
                assertTrue(refreshJob.await())

                // Because recentGeneration advanced during the request, recentStale must remain true!
                assertTrue(repository.recentStale)

                // A subsequent refreshRecent (call #3) catches up and clears recentStale.
                assertTrue(repository.refreshRecent())
                assertFalse(repository.recentStale)
            }
        } finally {
            releaseRecent.countDown()
            api.close()
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun serverTimeIsMonotonic() {
        val api = HabblaudApi("http://127.0.0.1:1")
        try {
            val repository = SessionRepository(api)
            repository.snapshot("""{"serverTime":1000,"agents":[]}""")
            assertEquals(1000L, repository.serverTime)
            repository.snapshot("""{"serverTime":900,"agents":[]}""")
            assertEquals(1000L, repository.serverTime)
            repository.snapshot("""{"serverTime":1500,"agents":[]}""")
            assertEquals(1500L, repository.serverTime)
            repository.snapshot("""{"agents":[]}""")
            assertEquals(1500L, repository.serverTime)
        } finally {
            api.close()
        }
    }

    @Test
    fun refreshRecentBeforeAccessDoesNotTouchWindowOrClearState() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val recentCalls = AtomicInteger(0)
        server.createContext("/") { exchange ->
            exchange.use {
                recentCalls.incrementAndGet()
                exchange.sendResponseHeaders(500, -1)
            }
        }
        server.start()
        val api = HabblaudApi("http://127.0.0.1:${server.address.port}")
        try {
            val repository = SessionRepository(api)
            assertFalse(repository.accessLoaded)
            assertFalse(repository.refreshRecent())
            assertEquals(0, recentCalls.get())
            assertFalse(repository.accessLoaded)
        } finally {
            api.close()
            server.stop(0)
        }
    }
}
