package br.com.xlinx.habblaud

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource

internal interface LiveAudio {
    suspend fun record(): ByteArray
    suspend fun play(pcm: ByteArray)
}

@Composable
internal expect fun rememberLiveAudio(onReady: (LiveAudio) -> Unit, onError: (String) -> Unit): (() -> Unit)?

private fun ReadingState.writable(item: SessionItem): Boolean =
    selected?.key == item.key && selected.agentId == item.agentId && selected.canMessage && !selected.permission &&
        !selected.sub && terminalAllowed && messagesAllowed && messageGuard && snapshotReady &&
        connection == "connected" && readingError == null && sessions.any {
            it.key == item.key && it.agentId == item.agentId && it.canMessage && !it.permission
        }

private fun ReadingState.idle() = selected?.status == "idle" || selected?.status == "waiting"

private fun ComposerState.clearForLive(item: SessionItem) = key == item.key && !loading && !sending &&
    draft.text.isEmpty() && draft.attachments.isEmpty() && !showUnknownOperation &&
    operation?.status !in pending && control?.status !in pending

private val pending = setOf("queued", "sent", "unknown")

private suspend fun ReadingController.sendLive(item: SessionItem, text: String): LiveReply {
    val reply = LiveReply(state.value.entries, text)
    messages.edit(text)
    val revision = messages.state.value.draft.revision
    messages.send(requireNotNull(item.agentId))
    withTimeout(60_000) {
        messages.state.first { current ->
            check(current.key == item.key && current.error == null)
            if (current.sending) return@first false
            val op = current.operation
            check(op != null && op.revision == revision && op.status != "failed" && op.status != "unknown")
            op.status == "delivered"
        }
    }
    return reply
}

private suspend fun ReadingController.readLive(
    item: SessionItem, reply: LiveReply, play: suspend (String) -> Unit,
) = withTimeout(300_000) {
    state.map { current ->
        check(current.writable(item))
        current.entries to current.idle()
    }.distinctUntilChanged().first { (entries, idle) ->
        suspend fun speak(finished: Boolean) {
            val chunks = withContext(Dispatchers.Default) { reply.take(entries, finished) }
            for (chunk in chunks) {
                check(state.value.writable(item))
                play(chunk)
            }
        }
        speak(false)
        if (!reply.answered || !idle) return@first false
        // O estado do agente e o transcript chegam em fluxos separados.
        delay(1200)
        val latest = state.value
        if (!latest.idle() || latest.entries != entries) return@first false
        speak(true)
        true
    }
}

@Composable
internal fun LiveControls(
    api: HabblaudApi, controller: ReadingController, state: ReadingState, composer: ComposerState,
    item: SessionItem, onSend: () -> Unit, onUnauthorized: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var live by remember { mutableStateOf<Job?>(null) }
    var playback by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var phase by remember { mutableStateOf(Res.string.live_starting) }
    var skip by remember { mutableStateOf(false) }
    val send by rememberUpdatedState(onSend)
    val failure = stringResource(Res.string.live_error)
    val interrupted = stringResource(Res.string.live_interrupted)
    val messages = controller.messages
    fun ready() = controller.state.value.let { it.writable(item) && it.idle() } && messages.state.value.clearForLive(item)
    fun stop() { live?.cancel(); live = null; playback = null }
    val request = rememberLiveAudio(onReady = { audio ->
        if (live == null) {
            phase = Res.string.live_starting
            live = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
                    check(ready())
                    api.liveStart()
                    while (isActive) {
                        check(ready())
                        phase = Res.string.live_listening
                        val revision = messages.state.value.draft.revision
                        val pcm = audio.record()
                        ensureActive()
                        check(ready() && messages.state.value.draft.revision == revision)
                        if (pcm.isEmpty()) continue
                        phase = Res.string.live_transcribing
                        val text = api.liveListen(pcm).trim()
                        if (text.isEmpty()) continue
                        ensureActive()
                        check(ready() && messages.state.value.draft.revision == revision)
                        check(text.length <= MESSAGE_TEXT_LIMIT && !text.startsWith('/'))
                        phase = Res.string.live_waiting
                        skip = false
                        send()
                        val reply = controller.sendLive(item, text)
                        controller.readLive(item, reply) { chunk ->
                            if (!skip) coroutineScope {
                                phase = Res.string.live_speaking
                                val speech = launch { audio.play(api.liveSpeak(chunk)) }
                                playback = speech
                                speech.join()
                                playback = null
                                phase = Res.string.live_waiting
                            }
                        }
                    }
                } catch (e: TimeoutCancellationException) {
                    error = failure
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is ApiException && e.status == 401) onUnauthorized()
                    error = failure
                } finally {
                    if (live == coroutineContext.job) {
                        playback = null
                        live = null
                    }
                }
            }
            live?.start()
        }
    }, onError = { error = it }) ?: return
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    val writable = state.writable(item)
    LaunchedEffect(writable) {
        if (!writable && live != null) {
            stop()
            error = interrupted
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (live == null) {
            TextButton(enabled = writable && state.idle() && composer.clearForLive(item), onClick = {
                error = null
                request()
            }) { Text(stringResource(Res.string.live)) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        } else {
            Text(stringResource(phase), Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
            if (playback != null) TextButton(onClick = { skip = true; playback?.cancel() }) {
                Text(stringResource(Res.string.live_skip))
            }
            TextButton(onClick = ::stop) { Text(stringResource(Res.string.live_stop)) }
        }
    }
}
