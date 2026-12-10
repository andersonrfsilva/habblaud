package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.deliveriesPath
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadCenterTest {
    private class Target(val name: String) : DownloadTarget {
        var bytes = 0
        override suspend fun write(bytes: ByteArray, count: Int) { this.bytes += count }
        override suspend fun complete() = SavedDownload("file:///$name", "$name (1)")
        override fun abort() {}
    }

    @Test fun runningDownloadOfTheSameKeyIsNotStartedTwiceAndOutlivesTheSheet() = runTest {
        val appScope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val center = DownloadCenter(appScope, create = { Target(it) })
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val first = center.start("file:/a", "a", {}) { write, _ -> calls++; gate.await(); write(ByteArray(3), 3) }
        val second = center.start("file:/a", "a", {}) { _, _ -> calls++ }
        advanceUntilIdle()
        assertSame(first, second)
        assertEquals(1, calls)
        assertTrue(first.running)
        // Fechar a janela não toca na fila: nada a cancelar.
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("a (1)", first.saved?.name)
        assertSame(first, center.lastSaved("file:/a"))
        assertNull(center.running("file:/a"))
        // "Baixar novamente" depois de salvo cria outro item.
        val again = center.start("file:/a", "a", {}) { _, _ -> }
        advanceUntilIdle()
        assertNotSame(first, again)
        assertEquals(2, center.items.size)
        center.clearFinished()
        assertTrue(center.items.isEmpty())
        appScope.cancel()
    }

    @Test fun failureKeepsStatusAndReportsIt() = runTest {
        val appScope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
        val center = DownloadCenter(appScope, create = { Target(it) })
        var failure: Exception? = null
        val item = center.start("delivery:x", "x", {}, onFailed = { failure = it }) { _, _ -> throw ApiException(404, detail = "gone") }
        advanceUntilIdle()
        assertEquals(404, item.errorStatus)
        assertEquals(404, (failure as? ApiException)?.status)
        assertNotNull(item.error)
        assertFalse(item.running)
        assertNull(center.lastSaved("delivery:x"))
        assertEquals("gone", item.error)
        // Tentar de novo troca a linha com falha por um novo download da mesma fonte.
        var attempts = 0
        val retried = center.start("delivery:y", "y", {}) { _, _ -> attempts++; throw ApiException(500, detail = "boom") }
        advanceUntilIdle()
        retried.retry!!()
        advanceUntilIdle()
        assertEquals(2, attempts)
        assertFalse(center.items.contains(retried))
        // Limpar concluídos remove salvos, falhos e cancelados.
        val cancelled = center.start("file:/c", "c", {}) { _, _ -> awaitCancellation() }
        advanceUntilIdle()
        cancelled.job!!.cancel()
        advanceUntilIdle()
        center.clearFinished()
        assertTrue(center.items.isEmpty())
        appScope.cancel()
    }

    @Test fun sessionQueryUsesAccountAndSessionOnly() {
        assertEquals("/api/deliveries", deliveriesPath(null))
        assertEquals("/api/deliveries?account=a%20b&session=s%2F1", deliveriesPath(SessionKey("http://x", "claude", "a b", "s/1")).replace("+", "%20"))
    }
}
