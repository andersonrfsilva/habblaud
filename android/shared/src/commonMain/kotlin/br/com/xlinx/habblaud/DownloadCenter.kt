package br.com.xlinx.habblaud

import androidx.compose.runtime.*
import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.downloadDelivery
import br.com.xlinx.habblaud.data.downloadFile
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.*

internal class FileDownload(val key: String, val name: String) {
    var received by mutableStateOf(0L)
    var total by mutableStateOf<Long?>(null)
    var saved by mutableStateOf<SavedDownload?>(null)
    var error by mutableStateOf<String?>(null)
    var errorStatus by mutableStateOf<Int?>(null)
    var cancelled by mutableStateOf(false)
    var job: Job? = null
    /** O 404 de um anexo já provocou recarga da lista, então a linha pode dizer que o item mudou. */
    var reloadRequested by mutableStateOf(false)
    var reloaded by mutableStateOf(false)
    /** Refaz o mesmo download (troca esta linha pela nova); só definido por `DownloadCenter.start`. */
    var retry: (() -> Unit)? = null
    val running get() = saved == null && error == null && !cancelled
}

/**
 * Fila de downloads de um servidor, acima das janelas de arquivos e entregas: fechar uma janela não cancela nem apaga o
 * histórico, e o mesmo arquivo nunca baixa duas vezes ao mesmo tempo, venha do toque na árvore, na entrega ou num link.
 * Chaves: `file:<caminho>` (árvore e links) e `delivery:<id>` (anexo de entrega).
 */
internal class DownloadCenter(
    private val scope: CoroutineScope,
    private val unauthorized: () -> Unit,
    private val create: suspend (String) -> DownloadTarget = ::createDownload,
    /** Baixa a fonte da chave com a API atual do servidor (resolvida a cada tentativa, inclusive no retry). */
    private val source: suspend (key: String, write: suspend (ByteArray, Int) -> Unit, progress: (Long, Long?) -> Unit) -> Unit,
) {
    /** O mais novo em cima. */
    val items = mutableStateListOf<FileDownload>()

    fun running(key: String): FileDownload? = items.firstOrNull { it.key == key && it.running }
    fun lastSaved(key: String): FileDownload? = items.firstOrNull { it.key == key && it.saved != null }
    fun clearFinished() { items.removeAll { !it.running } }
    fun cancelAll() { items.forEach { it.job?.cancel() } }

    /** Já em andamento para a mesma chave: devolve o existente sem iniciar outro. */
    fun start(key: String, name: String): FileDownload {
        running(key)?.let { return it }
        val item = FileDownload(key, name)
        items.add(0, item)
        item.retry = { items.remove(item); start(key, name) }
        item.job = scope.launch {
            var destination: DownloadTarget? = null
            try {
                val target = create(item.name)
                destination = target
                source(key, target::write) { received, total -> item.received = received; item.total = total }
                currentCoroutineContext().ensureActive()
                item.saved = target.complete()
                destination = null
            } catch (e: CancellationException) { item.cancelled = true; throw e }
            catch (e: Exception) {
                val status = (e as? ApiException)?.status
                if (status == 401) unauthorized()
                item.errorStatus = status
                item.error = (e as? ApiException)?.detail ?: e.message.orEmpty()
            } finally {
                destination?.let { target ->
                    try { withContext(NonCancellable + Dispatchers.Default) { target.abort() } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Preserve the download error or cancellation. */ }
                }
            }
        }
        return item
    }
}

/**
 * Filas por servidor presas ao processo, não à composição: a Activity recriada (rotação) e a troca de telas não as
 * perdem. A tela registra a cada composição como achar a API atual e como reagir a 401; logout/remoção cancela e solta.
 */
internal class DownloadRegistry(
    private val scope: CoroutineScope,
    private val create: suspend (String) -> DownloadTarget = ::createDownload,
) {
    @Volatile var api: (String) -> HabblaudApi? = { null }
    @Volatile var unauthorized: (String) -> Unit = {}
    // synchronized não existe no Kotlin/Native; o mapa é trocado inteiro por CAS. Criar um DownloadCenter não tem
    // efeito colateral, então o perdedor de uma corrida só é descartado.
    @OptIn(ExperimentalAtomicApi::class)
    private val centers = AtomicReference(emptyMap<String, DownloadCenter>())

    @OptIn(ExperimentalAtomicApi::class)
    fun center(origin: String): DownloadCenter {
        while (true) {
            val current = centers.load()
            current[origin]?.let { return it }
            val created = DownloadCenter(scope, { unauthorized(origin) }, create) { key, write, progress ->
                (api(origin) ?: error("Servidor indisponível")).downloadKey(key, write, progress)
            }
            if (centers.compareAndSet(current, current + (origin to created))) return created
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    fun drop(origin: String) {
        while (true) {
            val current = centers.load()
            val removed = current[origin] ?: return
            if (centers.compareAndSet(current, current - origin)) return removed.cancelAll()
        }
    }
}

internal val downloadRegistry = DownloadRegistry(CoroutineScope(SupervisorJob() + Dispatchers.Default))

/** Fonte padrão: `file:<caminho>` pela árvore, `delivery:<id>` por entrega. */
internal suspend fun HabblaudApi.downloadKey(key: String, write: suspend (ByteArray, Int) -> Unit, progress: (Long, Long?) -> Unit) {
    when {
        key.startsWith("file:") -> downloadFile(key.removePrefix("file:"), write, progress)
        key.startsWith("delivery:") -> downloadDelivery(key.removePrefix("delivery:"), write, progress)
        else -> error("Origem de download desconhecida")
    }
}

/**
 * Executa uma ação que grava em Downloads. Sem permissão (Android 8/9), guarda a ação, pede a permissão e a executa na
 * concessão; na negativa descarta a ação e liga `denied` para a janela mostrar a orientação.
 */
@Composable
internal fun DownloadActionGate(content: @Composable (run: (() -> Unit) -> Unit, denied: Boolean) -> Unit) {
    DownloadPermissionGate { allowed, request ->
        // Fila: um segundo toque durante o diálogo não perde o primeiro nem relança o pedido.
        val pending = remember { mutableStateListOf<() -> Unit>() }
        var asking by remember { mutableStateOf(false) }
        var denied by remember { mutableStateOf(false) }
        LaunchedEffect(allowed, pending.size) {
            if (allowed && pending.isNotEmpty()) {
                val actions = pending.toList()
                pending.clear()
                asking = false
                denied = false
                actions.forEach { it() }
            }
        }
        content({ action ->
            if (allowed) { denied = false; action() }
            else {
                pending.add(action)
                if (!asking) {
                    asking = true
                    request { granted -> asking = false; if (!granted) { pending.clear(); denied = true } }
                }
            }
        }, denied)
    }
}
