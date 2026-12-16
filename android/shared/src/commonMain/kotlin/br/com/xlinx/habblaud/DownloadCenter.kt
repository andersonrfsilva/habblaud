package br.com.xlinx.habblaud

import androidx.compose.runtime.*
import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.downloadDelivery
import br.com.xlinx.habblaud.data.downloadFile
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.*

internal class FileDownload(val artifact: Artifact) {
    val key get() = artifact.key
    val name get() = artifact.name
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
    /** Baixa a fonte da chave com a sessão atual do servidor, inclusive no retry. */
    private val source: suspend (key: String, write: suspend (ByteArray, Int) -> Unit, progress: (Long, Long?) -> Unit) -> Unit,
) {
    /** O mais novo em cima. */
    val items = mutableStateListOf<FileDownload>()

    fun running(key: String): FileDownload? = items.firstOrNull { it.key == key && it.running }
    fun lastSaved(key: String): FileDownload? = items.firstOrNull { it.key == key && it.saved != null }
    fun clearFinished() { items.removeAll { !it.running } }
    private val pendingPermission = mutableMapOf<Artifact, Boolean>()

    fun awaitPermission(artifact: Artifact, retry: Boolean) {
        pendingPermission[artifact] = retry
    }

    fun permissionResult(granted: Boolean) {
        val pending = pendingPermission.toList()
        pendingPermission.clear()
        if (granted) pending.forEach { (artifact, retry) -> start(artifact, retry) }
    }

    fun cancelAll() {
        pendingPermission.clear()
        items.forEach { it.job?.cancel() }
    }

    fun expiredDeliveries(session: SessionKey) =
        items.filter { it.artifact.session == session && it.errorStatus == 404 && !it.reloadRequested }

    fun deliveriesReloaded(session: SessionKey) {
        items.forEach { if (it.artifact.session == session && it.reloadRequested) it.reloaded = true }
    }

    /** Já em andamento para a mesma chave: devolve o existente sem iniciar outro. */
    fun start(artifact: Artifact, retry: Boolean = false): FileDownload {
        running(artifact.key)?.let { return it }
        if (retry) items.firstOrNull { it.artifact == artifact && it.saved == null && it.error != null }?.let { items.remove(it) }
        val item = FileDownload(artifact)
        items.add(0, item)
        item.job = scope.launch {
            var destination: DownloadTarget? = null
            try {
                val target = create(item.name)
                destination = target
                source(item.key, target::write) { received, total -> item.received = received; item.total = total }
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
 * perdem. A tela registra como reagir a 401; logout/remoção cancela e solta.
 */
internal class DownloadRegistry(
    private val scope: CoroutineScope,
    private val create: suspend (String) -> DownloadTarget = ::createDownload,
) {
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
            val created = DownloadCenter(scope, { drop(origin); unauthorized(origin) }, create) { key, write, progress ->
                // A composição pode fechar seu cliente HTTP na rotação. Só o cookie é compartilhado por origem.
                withContext(Dispatchers.Default) { HabblaudApi(origin).use { it.downloadKey(key, write, progress) } }
            }
            if (centers.compareAndSet(current, current + (origin to created))) return created
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    fun permissionResult(granted: Boolean) {
        centers.load().values.forEach { it.permissionResult(granted) }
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

internal val downloadRegistry = DownloadRegistry(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))

/** Fonte padrão: `file:<caminho>` pela árvore, `delivery:<id>` por entrega. */
internal suspend fun HabblaudApi.downloadKey(key: String, write: suspend (ByteArray, Int) -> Unit, progress: (Long, Long?) -> Unit) {
    when {
        key.startsWith("file:") -> downloadFile(key.removePrefix("file:"), write, progress)
        key.startsWith("delivery:") -> downloadDelivery(key.removePrefix("delivery:"), write, progress)
        else -> error("Origem de download desconhecida")
    }
}

@Composable
internal fun DownloadActionGate(center: DownloadCenter, content: @Composable (run: (Artifact, Boolean) -> Unit, denied: Boolean) -> Unit) {
    DownloadPermissionGate { allowed, request ->
        var denied by remember { mutableStateOf(false) }
        content({ artifact, retry ->
            if (allowed) {
                denied = false
                center.start(artifact, retry)
            } else {
                center.awaitPermission(artifact, retry)
                request { granted -> denied = !granted }
            }
        }, denied && !allowed)
    }
}
