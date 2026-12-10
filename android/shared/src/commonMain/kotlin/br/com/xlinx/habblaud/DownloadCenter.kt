package br.com.xlinx.habblaud

import androidx.compose.runtime.*
import br.com.xlinx.habblaud.data.ApiException
import kotlinx.coroutines.*

internal class FileDownload(val key: String, val name: String) {
    var received by mutableStateOf(0L)
    var total by mutableStateOf<Long?>(null)
    var saved by mutableStateOf<SavedDownload?>(null)
    var error by mutableStateOf<String?>(null)
    var errorStatus by mutableStateOf<Int?>(null)
    var cancelled by mutableStateOf(false)
    var job: Job? = null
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
    private val create: suspend (String) -> DownloadTarget = ::createDownload,
) {
    /** O mais novo em cima. */
    val items = mutableStateListOf<FileDownload>()

    fun running(key: String): FileDownload? = items.firstOrNull { it.key == key && it.running }
    fun lastSaved(key: String): FileDownload? = items.firstOrNull { it.key == key && it.saved != null }
    fun clearFinished() { items.removeAll { !it.running } }

    /** Já em andamento para a mesma chave: devolve o existente sem iniciar outro. */
    fun start(
        key: String,
        name: String,
        onUnauthorized: () -> Unit,
        onFailed: (Exception) -> Unit = {},
        download: suspend (write: suspend (ByteArray, Int) -> Unit, progress: (Long, Long?) -> Unit) -> Unit,
    ): FileDownload {
        running(key)?.let { return it }
        val item = FileDownload(key, name)
        items.add(0, item)
        item.retry = { items.remove(item); start(key, name, onUnauthorized, onFailed, download) }
        item.job = scope.launch {
            var destination: DownloadTarget? = null
            try {
                val target = create(item.name)
                destination = target
                download(target::write) { received, total -> item.received = received; item.total = total }
                currentCoroutineContext().ensureActive()
                item.saved = target.complete()
                destination = null
            } catch (e: CancellationException) { item.cancelled = true; throw e }
            catch (e: Exception) {
                val status = (e as? ApiException)?.status
                if (status == 401) onUnauthorized()
                item.errorStatus = status
                item.error = (e as? ApiException)?.detail ?: e.message.orEmpty()
                onFailed(e)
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
 * Executa uma ação que grava em Downloads. Sem permissão (Android 8/9), guarda a ação, pede a permissão e a executa na
 * concessão; na negativa descarta a ação e liga `denied` para a janela mostrar a orientação.
 */
@Composable
internal fun DownloadActionGate(content: @Composable (run: (() -> Unit) -> Unit, denied: Boolean) -> Unit) {
    DownloadPermissionGate { allowed, request ->
        var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
        var denied by remember { mutableStateOf(false) }
        LaunchedEffect(allowed, pending) {
            val action = pending
            if (allowed && action != null) {
                pending = null
                denied = false
                action()
            }
        }
        content({ action ->
            if (allowed) { denied = false; action() }
            else {
                pending = action
                request { granted -> if (!granted) { pending = null; denied = true } }
            }
        }, denied)
    }
}
