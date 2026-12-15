package br.com.xlinx.habblaud

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.StringResource
import kotlin.math.sqrt
import org.jetbrains.compose.resources.stringResource

internal interface LiveAudio {
    suspend fun record(onLevel: suspend (Int) -> Unit): ByteArray
    suspend fun play(pcm: ByteArray, onLevel: suspend (Int) -> Unit)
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

internal class LiveEntry(val start: (() -> Unit)? = null, val active: Boolean = false)

internal class VoiceWave {
    private val bars = FloatArray(48)
    private var next by mutableIntStateOf(0)

    suspend fun add(level: Int) = withContext(Dispatchers.Main.immediate) {
        bars[next] = sqrt(level / 4800f).coerceAtMost(1f)
        next = (next + 1) % bars.size
    }

    @Composable
    fun Draw(modifier: Modifier) {
        val color = MaterialTheme.colorScheme.primary
        Canvas(modifier.graphicsLayer()) {
            val count = (size.width / 5.dp.toPx()).toInt().coerceIn(1, bars.size)
            val step = size.width / count
            val first = next + bars.size - count
            repeat(count) { i ->
                val x = (i + .5f) * step
                val h = bars[(first + i) % bars.size] * size.height * .44f
                drawLine(color, Offset(x, center.y - h), Offset(x, center.y + h),
                    strokeWidth = minOf(3.dp.toPx(), step * .65f), cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun LivePanel(
    phase: StringResource, wave: VoiceWave, onPause: () -> Unit, onResume: () -> Unit,
    onSkip: () -> Unit, onStop: () -> Unit,
) {
    val listening = phase == Res.string.live_listening
    val paused = phase == Res.string.live_paused
    val speaking = phase == Res.string.live_speaking || phase == Res.string.live_preparing
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            when {
                listening -> FilledTonalIconButton(onClick = onPause) {
                    Icon(Icons.Default.Mic, stringResource(Res.string.live_pause))
                }
                paused -> FilledTonalIconButton(onClick = onResume) {
                    Icon(Icons.Default.MicOff, stringResource(Res.string.live_resume))
                }
                speaking -> FilledTonalIconButton(onClick = onSkip) {
                    Icon(Icons.Default.SkipNext, stringResource(Res.string.live_skip))
                }
                else -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(phase), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelLarge)
                if (listening || phase == Res.string.live_speaking) {
                    wave.Draw(Modifier.fillMaxWidth().height(30.dp))
                } else if (paused) {
                    Text(stringResource(Res.string.live_resume_hint), style = MaterialTheme.typography.bodySmall)
                }
            }
            FilledIconButton(onClick = onStop, colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
                Icon(Icons.Default.Stop, stringResource(Res.string.live_stop))
            }
        }
    }
}

@Composable
internal fun LiveControls(
    api: HabblaudApi, controller: ReadingController, state: ReadingState, composer: ComposerState,
    item: SessionItem, onSend: () -> Unit, onUnauthorized: () -> Unit,
): LiveEntry? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var live by remember { mutableStateOf<Job?>(null) }
    var playback by remember { mutableStateOf<Job?>(null) }
    var recording by remember { mutableStateOf<Job?>(null) }
    var wave by remember { mutableStateOf(VoiceWave()) }
    var error by remember { mutableStateOf<String?>(null) }
    var phase by remember { mutableStateOf(Res.string.live_starting) }
    var skip by remember { mutableStateOf(false) }
    val send by rememberUpdatedState(onSend)
    val failure = stringResource(Res.string.live_error)
    val interrupted = stringResource(Res.string.live_interrupted)
    val messages = controller.messages
    fun ready() = controller.state.value.let { it.writable(item) && it.idle() } && messages.state.value.clearForLive(item)
    fun stop() { live?.cancel(); live = null; playback = null; recording = null }
    val request = rememberLiveAudio(onReady = { audio ->
        if (live == null) {
            phase = Res.string.live_starting
            live = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
                    check(ready())
                    api.liveStart()
                    while (isActive) {
                        if (phase == Res.string.live_paused) snapshotFlow { phase }.first { it != Res.string.live_paused }
                        check(ready())
                        phase = Res.string.live_listening
                        val revision = messages.state.value.draft.revision
                        wave = VoiceWave()
                        val pcm = coroutineScope {
                            var result: ByteArray? = null
                            val capture = launch { result = audio.record(wave::add) }
                            recording = capture
                            capture.join()
                            recording = null
                            if (capture.isCancelled || phase == Res.string.live_paused) null else result
                        } ?: continue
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
                                phase = Res.string.live_preparing
                                val speech = launch {
                                    val response = api.liveSpeak(chunk)
                                    ensureActive()
                                    wave = VoiceWave()
                                    phase = Res.string.live_speaking
                                    audio.play(response, wave::add)
                                }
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
                        recording = null
                        live = null
                    }
                }
            }
            live?.start()
        }
    }, onError = { error = it }) ?: return null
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
    if (live == null) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (!writable || !state.idle() || !composer.clearForLive(item)) return null
        return LiveEntry(start = {
            if (live == null && ready()) {
                error = null
                request()
            }
        })
    }
    LivePanel(phase, wave,
        onPause = {
            recording?.let {
                phase = Res.string.live_paused
                it.cancel()
            }
        },
        onResume = { if (phase == Res.string.live_paused) phase = Res.string.live_starting },
        onSkip = { skip = true; playback?.cancel() },
        onStop = ::stop,
    )
    return LiveEntry(active = true)
}
