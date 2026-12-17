package br.com.xlinx.habblaud

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.ui.platform.testTag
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlin.time.TimeSource
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.StringResource
import kotlin.math.sqrt
import org.jetbrains.compose.resources.stringResource

internal interface LiveAudio {
    fun voice(item: SessionItem): Pair<String, Float>
    suspend fun record(wave: VoiceWave, listen: suspend (ByteArray) -> String): String
    suspend fun play(pcm: ByteArray, paused: () -> Boolean, onLevel: suspend (Int) -> Unit)
}

@Composable
internal expect fun LiveVoiceSettings(api: HabblaudApi)

@Composable
internal expect fun rememberLiveStart(scope: CoroutineScope, onReady: () -> LiveCall?, onError: (String) -> Unit): (() -> Unit)?

private fun ReadingState.callAvailable(item: SessionItem): Boolean =
    selected?.key == item.key && selected.agentId == item.agentId && !selected.sub &&
        terminalAllowed && messagesAllowed && messageGuard &&
        (readingError == null || readingError == "network") && sessions.any {
            it.key == item.key && it.agentId == item.agentId
        }

private fun ReadingState.writable(item: SessionItem): Boolean =
    callAvailable(item) && selected?.canMessage == true && !selected.permission &&
        snapshotReady && connection == "connected" && readingError == null

private fun ReadingState.idle() = selected?.status == "idle" || selected?.status == "waiting"

private fun ReadingState.liveActivity() = snapshotReady && connection == "connected" &&
    (selected?.permission == true || (selected?.status != null && !idle()))

private fun ComposerState.clearForLive(item: SessionItem) = key == item.key && !loading && !sending &&
    draft.text.isEmpty() && draft.attachments.isEmpty() && !showUnknownOperation &&
    operation?.status !in pending && control?.status !in pending

private val pending = setOf("queued", "sent", "unknown")

private suspend fun ReadingController.sendLive(item: SessionItem, text: String): LiveReply {
    val reply = LiveReply(state.value.entries, text)
    liveText.value = emptyMap()
    messages.edit(text)
    val revision = messages.state.value.draft.revision
    messages.send(requireNotNull(item.agentId))
    withTimeout(60_000) {
        combine(messages.state, state) { current, reading ->
            if (reading.liveActivity()) reply.noteActivity()
            current
        }.first { current ->
            check(current.key == item.key && current.error == null)
            if (current.sending) return@first false
            val op = current.operation
            check(op != null && op.revision == revision && op.status != "failed" && op.status != "unknown")
            op.status == "delivered"
        }
    }
    return reply
}

// Uma síntese adiantada, sem abrir duas requisições nem sobrepor duas falas.
internal class LiveSpeech(
    private val scope: CoroutineScope,
    private val synthesize: suspend (String) -> ByteArray,
    private val play: suspend (ByteArray) -> Unit,
) {
    private var preparing: Job? = null
    private var playing: Job? = null
    private var skipped = false

    fun skip() {
        skipped = true
        preparing?.cancel()
        playing?.cancel()
    }

    suspend fun queue(chunks: List<String>) {
        var i = 0
        while (!skipped && i < chunks.size) {
            // Agrupa só frases já disponíveis, sem atrasar o início da leitura.
            val text = buildString {
                append(chunks[i++])
                while (i < chunks.size && length + 1 + chunks[i].length <= 140) {
                    append(' ').append(chunks[i++])
                }
            }
            val request = scope.async { synthesize(text) }
            preparing = request
            request.join()
            preparing = null
            playing?.join()
            if (skipped) return
            val pcm = request.await()
            playing = scope.launch { play(pcm) }
        }
    }
}

internal suspend fun awaitLiveReply(
    state: StateFlow<ReadingState>,
    liveText: StateFlow<Map<String, TerminalEntry>>,
    terminalReady: StateFlow<Boolean>,
    paused: StateFlow<Boolean>,
    reply: LiveReply,
    enqueue: (List<String>) -> Unit,
    timeSource: TimeSource = TimeSource.Monotonic,
) = coroutineScope {
    val suspended = combine(paused, state) { manual, current -> manual || current.selected?.permission == true }
    val deadline = launch {
        var remaining = 300_000L
        while (true) {
            suspended.first { !it }
            val resumed = timeSource.markNow()
            check(remaining > 0 && withTimeoutOrNull(remaining) { suspended.first { it } } != null) {
                "O agente não concluiu o turno."
            }
            remaining -= resumed.elapsedNow().inWholeMilliseconds
        }
    }
    try {
        fun canFinish(current: ReadingState, synced: Boolean) = synced && current.snapshotReady &&
            current.connection == "connected" && current.idle() && current.selected?.permission != true
        combine(state, liveText, terminalReady) { current, partials, synced ->
            if (current.liveActivity()) reply.noteActivity()
            Triple(current.entries, canFinish(current, synced), partials)
        }.distinctUntilChanged().first { (entries, idle, partials) ->
            enqueue(reply.take(entries, false, partials.values))
            if (!idle || !reply.canFinish(entries)) return@first false
            // O estado do agente e o transcript chegam em fluxos separados.
            delay(1200)
            val latest = state.value
            if (!canFinish(latest, terminalReady.value) || latest.entries != entries || liveText.value != partials) return@first false
            enqueue(reply.take(entries, true))
            true
        }
    } finally {
        deadline.cancel()
    }
}

internal class LiveEntry(val start: (() -> Unit)? = null, val active: Boolean = false)

internal class VoiceWave {
    var partial by mutableStateOf("")
    var transcribing by mutableStateOf(false)
    var captureLimited by mutableStateOf(false)
    /** Pede para encerrar a gravação já e transcrever o que foi captado (sem esperar o silêncio). */
    var stopRequested by mutableStateOf(false)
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
internal fun LiveAvatarBadge(phase: StringResource, modifier: Modifier = Modifier) {
    val icon = when (phase) {
        Res.string.live_speaking -> Icons.Default.VolumeUp
        Res.string.live_paused -> Icons.Default.MicOff
        else -> Icons.Default.Mic
    }
    val pulse = if (phase == Res.string.live_listening || phase == Res.string.live_speaking) {
        rememberInfiniteTransition(label = "Live badge").animateFloat(
            initialValue = .8f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "Live activity",
        )
    } else null
    Surface(
        modifier = modifier.size(23.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, stringResource(phase), Modifier.size(16.dp).graphicsLayer {
                val scale = pulse?.value ?: 1f
                scaleX = scale
                scaleY = scale
            })
        }
    }
}

@Composable
internal fun LivePanel(
    phase: StringResource, wave: VoiceWave, onPause: () -> Unit, onResume: () -> Unit,
    onSkip: () -> Unit, onStop: () -> Unit, captureLimited: Boolean = wave.captureLimited,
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
                    if (listening && wave.partial.isNotBlank()) {
                        Text(wave.partial.takeLast(100), maxLines = 2, style = MaterialTheme.typography.bodySmall)
                    }
                } else if (paused) {
                    Text(stringResource(Res.string.live_resume_hint), style = MaterialTheme.typography.bodySmall)
                }
                if (captureLimited) {
                    Text(stringResource(Res.string.live_capture_limit), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (!listening && !paused) IconButton(onClick = onPause) {
                Icon(Icons.Default.Pause, stringResource(Res.string.live_pause_call))
            }
            // Ambiente com ruído: o silêncio pode nunca chegar; encerra a fala e envia o que foi captado.
            if (listening) FilledIconButton(onClick = { wave.stopRequested = true }, enabled = !wave.stopRequested,
                modifier = Modifier.testTag("live-send-now")) {
                Icon(Icons.AutoMirrored.Filled.Send, stringResource(Res.string.live_send_now))
            }
            FilledIconButton(onClick = onStop, colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
                Icon(Icons.Default.Stop, stringResource(Res.string.live_stop))
            }
        }
    }
}

// Só o serviço possui a conexão e os trabalhos da ligação. A tela pode desaparecer.
internal class LiveCall private constructor(val item: SessionItem, private val delivery: String) {
    companion object {
        var current by mutableStateOf<LiveCall?>(null)
            private set
        var failed by mutableStateOf<SessionKey?>(null)
            private set

        fun begin(item: SessionItem, delivery: String): LiveCall? {
            if (current != null) return null
            failed = null
            return LiveCall(item, delivery).also { current = it }
        }
    }

    val id = kotlin.random.Random.nextLong().toString()
    private var job: Job? = null
    private var recording: Job? = null
    private var speech: LiveSpeech? = null
    private var stage by mutableStateOf(Res.string.live_starting)
    private val pauseState = MutableStateFlow(false)
    var paused by mutableStateOf(false)
        private set
    private var blocked by mutableStateOf<StringResource?>(null)
    var captureLimited by mutableStateOf(false)
        private set
    val phase get() = when {
        paused -> Res.string.live_paused
        blocked != null -> requireNotNull(blocked)
        stage == Res.string.live_listening && wave.transcribing -> Res.string.live_transcribing
        else -> stage
    }
    var wave by mutableStateOf(VoiceWave())
        private set

    fun stop() {
        if (current !== this) return
        job?.cancel() ?: run { current = null }
    }

    fun togglePause() {
        paused = !paused
        pauseState.value = paused
        if (paused) recording?.cancel()
    }

    fun skip() {
        speech?.skip()
        stage = Res.string.live_waiting
    }

    private suspend fun awaitResume() {
        pauseState.first { !it }
        currentCoroutineContext().ensureActive()
    }

    suspend fun run(audio: LiveAudio) {
        if (current !== this || job != null) return
        try {
            coroutineScope {
                job = coroutineContext.job
                val api = withContext(Dispatchers.IO) { HabblaudApi(item.key.origin) }
                try {
                    val controller = ReadingController(api, LocalStateStore(), this) {
                        failed = item.key
                        stop()
                    }
                    try {
                        controller.messages.deliverAs = delivery
                        controller.startLive(item)
                        withTimeout(30_000) {
                            controller.liveReady.first { it }
                            controller.messages.state.first { it.key == item.key && !it.loading }
                        }
                        val monitor = launch {
                            combine(controller.state, controller.liveReady) { state, synced -> state to synced }
                                .collect { (state, synced) ->
                                    check(state.callAvailable(item)) { "Sessão da ligação indisponível." }
                                    blocked = when {
                                        !synced || !state.snapshotReady || state.connection != "connected" -> Res.string.live_reconnecting
                                        state.selected?.permission != true -> null
                                        state.selected.permissionQuestion -> Res.string.live_question_pending
                                        else -> Res.string.live_permission_pending
                                    }
                                }
                        }
                        try { converse(api, controller, audio) } finally { monitor.cancel() }
                    } finally {
                        controller.stop()
                    }
                } finally {
                    api.close()
                }
            }
        } catch (_: TimeoutCancellationException) {
            failed = item.key
        } catch (_: CancellationException) {
            // Encerramento pelo usuário ou pelo Android.
        } catch (_: Exception) {
            failed = item.key
        } finally {
            if (current === this) current = null
        }
    }

    private suspend fun converse(api: HabblaudApi, controller: ReadingController, audio: LiveAudio) {
        val messages = controller.messages
        fun ready(state: ReadingState = controller.state.value, synced: Boolean = controller.liveReady.value) =
            synced && state.writable(item) && state.idle()
        val readyToListen = combine(controller.state, controller.liveReady, pauseState) { state, synced, manual ->
            !manual && ready(state, synced)
        }
        api.liveStart()
        while (true) {
            readyToListen.first { it }
            if (paused || !ready()) continue
            check(messages.state.value.clearForLive(item))
            stage = Res.string.live_listening
            val revision = messages.state.value.draft.revision
            wave = VoiceWave()
            captureLimited = false
            val text = coroutineScope {
                val capture = async {
                    if (!paused && ready()) audio.record(wave, api::liveListen).trim() else ""
                }
                recording = capture
                val guard = launch {
                    readyToListen.first { !it }
                    capture.cancel()
                }
                try {
                    capture.join()
                    if (capture.isCancelled) null else capture.await()
                } finally {
                    guard.cancel()
                    recording = null
                }
            } ?: continue
            if (text.isEmpty() || paused || !ready()) continue
            currentCoroutineContext().ensureActive()
            check(messages.state.value.draft.revision == revision && messages.state.value.clearForLive(item))
            captureLimited = wave.captureLimited
            check(text.length <= MESSAGE_TEXT_LIMIT && !text.startsWith('/'))
            stage = Res.string.live_waiting
            val reply = controller.sendLive(item, text)
            val (voice, speed) = audio.voice(item)
            wave = VoiceWave()
            coroutineScope {
                var preparing = false
                val turn = LiveSpeech(this, synthesize = { chunk ->
                    awaitResume()
                    preparing = true
                    if (stage != Res.string.live_speaking) stage = Res.string.live_preparing
                    try {
                        api.liveSpeak(chunk, voice, speed)
                    } finally {
                        preparing = false
                    }
                }, play = { response ->
                    awaitResume()
                    stage = Res.string.live_speaking
                    try {
                        audio.play(response, { paused }, wave::add)
                    } finally {
                        stage = if (preparing) Res.string.live_preparing else Res.string.live_waiting
                    }
                })
                speech = turn
                // A chegada da resposta tem seu próprio prazo. Toda fala aguarda a retomada, inclusive a final.
                val chunks = Channel<List<String>>(Channel.UNLIMITED)
                launch { for (batch in chunks) turn.queue(batch) }
                try {
                    withContext(Dispatchers.Default) {
                        awaitLiveReply(controller.state, controller.liveText, controller.liveReady, pauseState, reply, {
                            if (it.isNotEmpty()) chunks.trySend(it).getOrThrow()
                        })
                    }
                } finally {
                    chunks.close()
                }
            }
            speech = null
        }
    }
}

@Composable
internal fun LiveControls(
    controller: ReadingController, state: ReadingState, composer: ComposerState,
    item: SessionItem, canStart: Boolean, scope: CoroutineScope, onStart: () -> Unit,
): LiveEntry? {
    val call = LiveCall.current
    if (call == null && !canStart || call != null && call.item.key != item.key) return null
    var error by remember { mutableStateOf<String?>(null) }
    val request = rememberLiveStart(scope, onReady = {
        val messages = controller.messages
        val latest = controller.state.value
        if (latest.writable(item) && latest.idle() && messages.state.value.clearForLive(item)) {
            LiveCall.begin(item, messages.deliverAs)?.also { onStart() }
        } else null
    }, onError = { error = it }) ?: return null
    if (call != null) {
        LivePanel(call.phase, call.wave, call::togglePause, call::togglePause, call::skip, call::stop,
            call.captureLimited || call.wave.captureLimited)
        return LiveEntry(active = true)
    }
    val problem = error ?: if (LiveCall.failed == item.key) stringResource(Res.string.live_error) else null
    if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    if (!state.writable(item) || !state.idle() || !composer.clearForLive(item)) return null
    return LiveEntry(start = { error = null; request() })
}
