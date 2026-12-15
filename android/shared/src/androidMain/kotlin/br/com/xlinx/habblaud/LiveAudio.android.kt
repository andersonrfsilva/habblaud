package br.com.xlinx.habblaud

import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.RECORD_AUDIO
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import br.com.xlinx.habblaud.data.SessionItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.abs

@Composable
internal actual fun rememberLiveStart(onReady: () -> LiveCall?, onError: (String) -> Unit): (() -> Unit)? {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        when {
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ->
                onError("Abra a conversa para iniciar o Live.")
            context.checkSelfPermission(RECORD_AUDIO) != PERMISSION_GRANTED ->
                onError("Permita o uso do microfone para iniciar o Live.")
            else -> LiveCallService.start(context, onReady, onError)
        }
    }
    return {
        permission.launch(if (Build.VERSION.SDK_INT >= 33) arrayOf(RECORD_AUDIO, POST_NOTIFICATIONS) else arrayOf(RECORD_AUDIO))
    }
}

private const val RATE = 16_000
private const val FRAME = RATE / 50 // 20 ms
private const val PCM = AudioFormat.ENCODING_PCM_16BIT
private const val PLAY_RATE = 24_000
private const val LEVELS_PER_SECOND = 20

internal fun pcmLevel(samples: ShortBuffer, start: Int, end: Int): Int {
    var sum = 0L
    for (i in start until end) sum += abs(samples[i].toInt())
    return (sum / (end - start)).toInt()
}

internal class VoiceGate {
    private var noise = 80.0
    private var voiced = 0
    private var quiet = 0
    private var frames = 0
    var start = -1
        private set

    fun finished(level: Int): Boolean {
        frames++
        if (start < 0) {
            if (level > maxOf(180.0, noise * 3)) {
                if (++voiced == 4) start = maxOf(0, frames - voiced - 15) * FRAME
            } else {
                voiced = 0
                noise += (level - noise) * 0.08
            }
        } else {
            quiet = if (level < maxOf(120.0, noise * 1.8)) quiet + 1 else 0
        }
        return quiet >= 40
    }
}

internal fun Context.liveVoice(origin: String, cast: String?): Pair<String, Float> {
    val prefs = getSharedPreferences("live_voice", Context.MODE_PRIVATE)
    val override = cast?.let { prefs.getString("$origin:$it", null) }
    val voice = override ?: prefs.getString("voice", null) ?: "pf_dora"
    return voice to prefs.getFloat("speed", 1f)
}

internal class AndroidLiveAudio(private val context: Context) : LiveAudio {
    private val manager = checkNotNull(context.getSystemService(AudioManager::class.java))
    override fun voice(item: SessionItem) = context.liveVoice(item.key.origin, item.cast)

    override suspend fun record(onLevel: suspend (Int) -> Unit): ByteArray = withContext(Dispatchers.IO) {
        check(context.checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) { "Microfone sem permissão." }
        ensureActive()
        check(manager.mode == AudioManager.MODE_NORMAL) { "Outra ligação em andamento." }
        val mono = AudioFormat.CHANNEL_IN_MONO
        val min = AudioRecord.getMinBufferSize(RATE, mono, PCM)
        check(min > 0) { "Microfone incompatível com o Live." }
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, mono, PCM, maxOf(min, FRAME * 8))
        val samples = ShortArray(RATE * 20)
        val input = ShortBuffer.wrap(samples)
        var nextLevel = RATE / LEVELS_PER_SECOND
        val gate = VoiceGate()
        var count = 0
        try {
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microfone indisponível." }
            val deadline = SystemClock.elapsedRealtime() + 20_000
            while (count < samples.size && SystemClock.elapsedRealtime() < deadline) {
                ensureActive()
                val n = mic.read(samples, count, FRAME - count % FRAME, AudioRecord.READ_NON_BLOCKING)
                check(n >= 0) { "Erro ao gravar o áudio." }
                if (n == 0) {
                    delay(10)
                    continue
                }
                count += n
                if (count % FRAME != 0) continue
                val level = pcmLevel(input, count - FRAME, count)
                if (count >= nextLevel) {
                    check(manager.mode == AudioManager.MODE_NORMAL) { "Outra ligação em andamento." }
                    onLevel(level)
                    nextLevel += RATE / LEVELS_PER_SECOND
                }
                if (gate.finished(level)) break
            }
        } finally {
            mic.release()
        }
        if (gate.start < 0) return@withContext ByteArray(0)
        val bytes = ByteBuffer.allocate((count - gate.start) * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(samples, gate.start, count - gate.start)
        bytes.array()
    }

    override suspend fun play(pcm: ByteArray, paused: () -> Boolean, onLevel: suspend (Int) -> Unit) = withContext(Dispatchers.IO) {
        require(pcm.isNotEmpty() && pcm.size % 2 == 0 && pcm.size <= 1_440_000) { "Áudio inválido." }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(PLAY_RATE).setEncoding(PCM)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size)
            .build()
        try {
            check(track.write(pcm, 0, pcm.size) == pcm.size) { "Erro ao carregar o áudio." }
            ensureActive()
            val output = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var lastHead = 0
            val interval = PLAY_RATE / LEVELS_PER_SECOND
            if (paused()) snapshotFlow { paused() }.first { !it }
            track.play()
            var deadline = SystemClock.elapsedRealtime() + pcm.size / 48 + 2_000
            while (true) {
                if (paused()) {
                    track.pause()
                    val since = SystemClock.elapsedRealtime()
                    snapshotFlow { paused() }.first { !it }
                    deadline += SystemClock.elapsedRealtime() - since
                    track.play()
                }
                val head = track.playbackHeadPosition.coerceAtMost(output.limit())
                if (head / interval > lastHead / interval || head == output.limit()) {
                    onLevel(pcmLevel(output, lastHead, head))
                    lastHead = head
                }
                if (head == output.limit()) break
                check(SystemClock.elapsedRealtime() < deadline) { "Tempo esgotado ao reproduzir o áudio." }
                delay(15)
            }
        } finally {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
            } finally {
                track.release()
            }
        }
    }
}
