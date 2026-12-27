package br.com.xlinx.habblaud

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.httpClient
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import java.io.File
import java.io.IOException

private const val CHECK_INTERVAL_NS = 6 * 60 * 60 * 1_000_000_000L

/** O pacote confere, mas não deu para instalar; [text] diz o motivo. */
internal class AppInstallException(val text: StringResource, cause: Throwable? = null) : IOException(cause)

/** O que muda de um sistema para outro na atualização. */
internal interface AppUpdateHost {
    /** `app_id` no Updater. */
    val app: String
    val extension: String
    val directory: File
    val installedVersion: String
    var dismissedVersion: String?
    /** Instala assim que o download termina, sem outro clique. */
    val installsAfterDownload: Boolean
    val readyText: StringResource
    val installLabel: StringResource

    /** Lança [AppReleaseMismatch] e apaga o arquivo se ele não for a versão anunciada. */
    fun check(file: File, release: AppRelease)
    suspend fun install(file: File, release: AppRelease)
}

internal sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    data class Downloading(val release: AppRelease) : UpdateState
    data class Ready(val release: AppRelease, val file: File) : UpdateState
    /** Sem `release`, falhou a verificação; com ela, o download ou a instalação. */
    data class Failed(val error: Exception, val release: AppRelease?) : UpdateState
}

/** Preso ao processo, não à composição: o download sobrevive à rotação. */
internal class AppUpdate(val host: AppUpdateHost) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var checkedAt: Long? = null
    var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    var received by mutableLongStateOf(0L)
        private set

    private fun run(failed: (Exception) -> UpdateState, block: suspend () -> Unit) {
        val previous = job
        if (previous?.isActive == true) return
        job = scope.launch {
            // O trabalho cancelado ainda pode estar apagando o `.part`.
            previous?.join()
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                state = failed(e)
            }
        }
    }

    fun check(manual: Boolean) {
        val before = state
        if (!manual) {
            // Há um diálogo aberto: a verificação automática não o substitui.
            if (before is UpdateState.Available || before is UpdateState.Downloading || before is UpdateState.Ready) return
            if (before is UpdateState.Failed && before.release != null) return
            if (checkedAt?.let { System.nanoTime() - it < CHECK_INTERVAL_NS } == true) return
        }
        run({ if (manual) UpdateState.Failed(it, null) else before }) {
            state = UpdateState.Checking
            state = withContext(Dispatchers.IO) {
                val release = httpClient().use { it.checkAppRelease(host.app, host.installedVersion) }
                when {
                    release == null -> { host.directory.deleteRecursively(); UpdateState.Current }
                    !manual && host.dismissedVersion == release.version -> UpdateState.Idle
                    else -> UpdateState.Available(release)
                }
            }
            checkedAt = System.nanoTime()
        }
    }

    fun download(release: AppRelease) = run({ UpdateState.Failed(it, release) }) {
        received = 0
        state = UpdateState.Downloading(release)
        val file = withContext(Dispatchers.IO) {
            httpClient().use { client -> client.downloadAppRelease(host.app, host.extension, release, host.directory) { received = it } }
        }
        open(release, file, install = host.installsAfterDownload)
    }

    fun install(ready: UpdateState.Ready) = run({ UpdateState.Failed(it, ready.release) }) {
        open(ready.release, ready.file, install = true)
    }

    private suspend fun open(release: AppRelease, file: File, install: Boolean) {
        withContext(Dispatchers.IO) { host.check(file, release) }
        state = UpdateState.Ready(release, file)
        if (install && LiveCall.current == null) host.install(file, release)
    }

    fun close() {
        job?.cancel()
        state = UpdateState.Idle
    }

    fun later(release: AppRelease) {
        host.dismissedVersion = release.version
        close()
    }
}

internal fun appUpdateUi(update: AppUpdate) =
    AppUpdateUi(settings = { UpdateSettings(update) }, prompt = { UpdatePrompt(update) })

@Composable
private fun UpdateSettings(update: AppUpdate) {
    val state = update.state
    TextButton(
        onClick = { update.check(manual = true) },
        modifier = Modifier.padding(horizontal = 8.dp),
        enabled = state !is UpdateState.Checking && state !is UpdateState.Downloading,
    ) { Text(stringResource(Res.string.update_check)) }
    val status = when (state) {
        UpdateState.Checking -> stringResource(Res.string.update_checking)
        UpdateState.Current -> stringResource(Res.string.update_current)
        is UpdateState.Failed -> updateError(state.error)
        else -> return
    }
    Text(
        status,
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = if (state is UpdateState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun UpdatePrompt(update: AppUpdate) {
    when (val state = update.state) {
        UpdateState.Idle, UpdateState.Checking, UpdateState.Current -> Unit
        is UpdateState.Available -> UpdateDialog(update, state.release, Res.string.update_now, { update.download(state.release) }) {
            Text(stringResource(Res.string.update_size, fileSize(state.release.size)))
        }
        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(Res.string.update_downloading, state.release.version)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(
                        progress = { (update.received.toFloat() / state.release.size).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(stringResource(Res.string.update_progress, fileSize(update.received), fileSize(state.release.size)))
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = update::close) { Text(stringResource(Res.string.cancel)) } },
        )
        is UpdateState.Ready -> {
            val inCall = LiveCall.current != null
            UpdateDialog(update, state.release, update.host.installLabel, { update.install(state) }, enabled = !inCall) {
                Text(stringResource(if (inCall) Res.string.update_in_call else update.host.readyText))
            }
        }
        is UpdateState.Failed -> state.release?.let { release ->
            UpdateDialog(update, release, Res.string.update_retry, { update.download(release) }) {
                Text(
                    updateError(state.error),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun UpdateDialog(
    update: AppUpdate, release: AppRelease, action: StringResource, onAction: () -> Unit, enabled: Boolean = true, text: @Composable () -> Unit,
) = AlertDialog(
    onDismissRequest = update::close,
    title = { Text(stringResource(Res.string.update_available, release.version)) },
    text = text,
    confirmButton = { TextButton(onClick = onAction, enabled = enabled) { Text(stringResource(action)) } },
    dismissButton = { TextButton(onClick = { update.later(release) }) { Text(stringResource(Res.string.update_later)) } },
)

@Composable
private fun updateError(error: Exception): String = when (error) {
    is ApiException ->
        if (error.status == 429) stringResource(Res.string.rate_limited, error.retryAfter ?: "60")
        else stringResource(Res.string.http_error, error.status)
    is AppReleaseMismatch -> stringResource(Res.string.update_mismatch)
    is AppInstallException -> stringResource(error.text)
    else -> stringResource(Res.string.network_error)
}
