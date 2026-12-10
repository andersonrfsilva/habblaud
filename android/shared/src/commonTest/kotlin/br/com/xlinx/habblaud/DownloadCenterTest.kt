package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadCenterTest {
    private class Target(val name: String) : DownloadTarget {
        override suspend fun write(bytes: ByteArray, count: Int) {}
        override suspend fun complete() = SavedDownload("file:///$name", "$name (1)")
        override fun abort() {}
    }

    private fun TestScope.center(unauthorized: () -> Unit = {}, source: suspend (String, suspend (ByteArray, Int) -> Unit) -> Unit): Pair<DownloadCenter, CoroutineScope> {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        return DownloadCenter(scope, unauthorized, { Target(it) }) { key, write, _ -> source(key, write) } to scope
    }

    @Test fun runningDownloadOfTheSameKeyIsNotStartedTwiceAndOutlivesTheSheet() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val (center, scope) = center { _, write -> calls++; gate.await(); write(ByteArray(3), 3) }
        val first = center.start("file:/a", "a")
        val second = center.start("file:/a", "a")
        advanceUntilIdle()
        assertSame(first, second)
        assertEquals(1, calls)
        assertTrue(first.running)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("a (1)", first.saved?.name)
        assertSame(first, center.lastSaved("file:/a"))
        assertNull(center.running("file:/a"))
        val again = center.start("file:/a", "a")
        advanceUntilIdle()
        assertNotSame(first, again)
        assertEquals(2, center.items.size)
        center.clearFinished()
        assertTrue(center.items.isEmpty())
        scope.cancel()
    }

    @Test fun failureKeepsServerDetailRetryReplacesRowAndClearRemovesAllFinished() = runTest {
        var attempts = 0
        var unauthorized = 0
        val (center, scope) = center({ unauthorized++ }) { key, _ ->
            when (key) {
                "delivery:x" -> throw ApiException(404, detail = "gone")
                "file:/y" -> { attempts++; throw ApiException(401, detail = "boom") }
                else -> awaitCancellation()
            }
        }
        val item = center.start("delivery:x", "x")
        advanceUntilIdle()
        assertEquals(404, item.errorStatus)
        assertEquals("gone", item.error)
        assertFalse(item.running)
        val failed = center.start("file:/y", "y")
        advanceUntilIdle()
        failed.retry!!()
        advanceUntilIdle()
        assertEquals(2, attempts)
        assertEquals(2, unauthorized)
        assertFalse(center.items.contains(failed))
        val cancelled = center.start("file:/c", "c")
        advanceUntilIdle()
        center.cancelAll()
        advanceUntilIdle()
        assertTrue(cancelled.cancelled)
        center.clearFinished()
        assertTrue(center.items.isEmpty())
        scope.cancel()
    }

    @Test fun sessionQueryUsesAccountAndSessionOnly() {
        assertEquals("/api/deliveries", deliveriesPath(null))
        assertEquals("/api/deliveries?account=a%20b&session=s%2F1", deliveriesPath(SessionKey("http://x", "claude", "a b", "s/1")).replace("+", "%20"))
    }

    @Test fun subagentUsesItsOwnServerSessionOrFallsBackToTheParent() {
        val parent = SessionItem(SessionKey("http://x", "codex", "acc", "parent"), "p", "t", null, null, null)
        fun sub(sessionId: String?) = subSession(parent, SubAgent(id = "s1", name = "n", avatar = null, advisor = false, activity = null, sessionId = sessionId))
        assertEquals(parent.key, deliverySessionKey(parent))
        assertEquals(parent.key.copy(sessionId = "thread-1"), deliverySessionKey(sub("thread-1")))
        assertEquals(parent.key, deliverySessionKey(sub(null)))
        assertEquals(parent.key, deliverySessionKey(sub("")))
    }

    @Test fun registryKeepsTheCenterAcrossRecompositionsAndDropCancelsIt() = runTest {
        val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val registry = DownloadRegistry(scope) { Target(it) }
        val first = registry.center("http://a")
        assertSame(first, registry.center("http://a"))
        assertNotSame(first, registry.center("http://b"))
        // Sem API registrada o download falha com mensagem, sem derrubar o escopo.
        val item = first.start("file:/x", "x")
        advanceUntilIdle()
        assertNotNull(item.error)
        registry.drop("http://a")
        assertNotSame(first, registry.center("http://a"))
        scope.cancel()
    }
}
