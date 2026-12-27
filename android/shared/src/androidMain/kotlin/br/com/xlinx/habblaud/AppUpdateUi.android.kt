package br.com.xlinx.habblaud

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.SystemClock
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
import androidx.core.content.FileProvider
import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.httpClient
import br.com.xlinx.habblaud.data.storageContext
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

private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

private sealed interface UpdateState {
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
private object AppUpdate {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val directory get() = File(storageContext.cacheDir, "updates")
    private val preferences get() = storageContext.getSharedPreferences("app_update", Context.MODE_PRIVATE)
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
            if (checkedAt?.let { SystemClock.elapsedRealtime() - it < CHECK_INTERVAL_MS } == true) return
        }
        run({ if (manual) UpdateState.Failed(it, null) else before }) {
            state = UpdateState.Checking
            state = withContext(Dispatchers.IO) {
                val installed = storageContext.packageManager.getPackageInfo(storageContext.packageName, 0).versionName.orEmpty()
                val release = httpClient().use { it.checkAppRelease(installed) }
                when {
                    release == null -> { directory.deleteRecursively(); UpdateState.Current }
                    !manual && preferences.getString("dismissed", null) == release.version -> UpdateState.Idle
                    else -> UpdateState.Available(release)
                }
            }
            checkedAt = SystemClock.elapsedRealtime()
        }
    }

    fun download(release: AppRelease) = run({ UpdateState.Failed(it, release) }) {
        received = 0
        state = UpdateState.Downloading(release)
        val file = withContext(Dispatchers.IO) {
            httpClient().use { client -> client.downloadAppRelease(release, directory) { received = it } }
        }
        open(release, file)
    }

    fun install(ready: UpdateState.Ready) = run({ UpdateState.Failed(it, ready.release) }) { open(ready.release, ready.file) }

    private suspend fun open(release: AppRelease, file: File) {
        withContext(Dispatchers.IO) { checkAppPackage(storageContext, file, release) }
        state = UpdateState.Ready(release, file)
        if (LiveCall.current != null) return
        val uri = FileProvider.getUriForFile(storageContext, "${storageContext.packageName}.downloads", file)
        storageContext.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun close() {
        job?.cancel()
        state = UpdateState.Idle
    }

    fun later(release: AppRelease) {
        preferences.edit().putString("dismissed", release.version).apply()
        close()
    }
}

/** Verificação automática; o build debug não aceita o APK release, que tem outra chave. */
fun checkAppUpdateOnStart() {
    if (storageContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return
    AppUpdate.check(manual = false)
}

val androidAppUpdateUi = AppUpdateUi(settings = { UpdateSettings() }, prompt = { UpdatePrompt() })

@Composable
private fun UpdateSettings() {
    val state = AppUpdate.state
    TextButton(
        onClick = { AppUpdate.check(manual = true) },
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
private fun UpdatePrompt() {
    when (val state = AppUpdate.state) {
        UpdateState.Idle, UpdateState.Checking, UpdateState.Current -> Unit
        is UpdateState.Available -> UpdateDialog(state.release, Res.string.update_now, { AppUpdate.download(state.release) }) {
            Text(stringResource(Res.string.update_size, fileSize(state.release.size)))
        }
        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(Res.string.update_downloading, state.release.version)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(
                        progress = { (AppUpdate.received.toFloat() / state.release.size).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(stringResource(Res.string.update_progress, fileSize(AppUpdate.received), fileSize(state.release.size)))
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = AppUpdate::close) { Text(stringResource(Res.string.cancel)) } },
        )
        is UpdateState.Ready -> {
            val inCall = LiveCall.current != null
            UpdateDialog(state.release, Res.string.update_install, { AppUpdate.install(state) }, enabled = !inCall) {
                Text(stringResource(if (inCall) Res.string.update_in_call else Res.string.update_ready))
            }
        }
        is UpdateState.Failed -> state.release?.let { release ->
            UpdateDialog(release, Res.string.update_retry, { AppUpdate.download(release) }) {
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
    release: AppRelease, action: StringResource, onAction: () -> Unit, enabled: Boolean = true, text: @Composable () -> Unit,
) = AlertDialog(
    onDismissRequest = AppUpdate::close,
    title = { Text(stringResource(Res.string.update_available, release.version)) },
    text = text,
    confirmButton = { TextButton(onClick = onAction, enabled = enabled) { Text(stringResource(action)) } },
    dismissButton = { TextButton(onClick = { AppUpdate.later(release) }) { Text(stringResource(Res.string.update_later)) } },
)

@Composable
private fun updateError(error: Exception): String = when (error) {
    is ApiException ->
        if (error.status == 429) stringResource(Res.string.rate_limited, error.retryAfter ?: "60")
        else stringResource(Res.string.http_error, error.status)
    is AppReleaseMismatch -> stringResource(Res.string.update_mismatch)
    is ActivityNotFoundException, is SecurityException -> stringResource(Res.string.update_install_error)
    else -> stringResource(Res.string.network_error)
}
