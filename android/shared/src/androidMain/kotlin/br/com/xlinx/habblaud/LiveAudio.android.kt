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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

@Composable
internal actual fun rememberLiveStart(scope: CoroutineScope, onReady: () -> LiveCall?, onError: (String) -> Unit): (() -> Unit)? {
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

private const val PCM = AudioFormat.ENCODING_PCM_16BIT
private const val PLAY_RATE = 24_000

internal fun Context.liveSilenceSeconds() =
    getSharedPreferences("live_voice", Context.MODE_PRIVATE).getInt("silenceSeconds", 3).coerceIn(1, 5)

internal fun Context.liveVoice(origin: String, cast: String?): Pair<String, Float> {
    val prefs = getSharedPreferences("live_voice", Context.MODE_PRIVATE)
    val override = cast?.let { prefs.getString("$origin:$it", null) }
    val voice = override ?: prefs.getString("voice", null) ?: "pf_dora"
    return voice to prefs.getFloat("speed", 1f)
}

internal class AndroidLiveAudio(private val context: Context) : LiveAudio {
    private val manager = checkNotNull(context.getSystemService(AudioManager::class.java))
    override fun voice(item: SessionItem) = context.liveVoice(item.key.origin, item.cast)

    override suspend fun record(wave: VoiceWave, listen: suspend (ByteArray) -> String): String = withContext(Dispatchers.IO) {
        check(context.checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) { "Microfone sem permissão." }
        ensureActive()
        check(manager.mode == AudioManager.MODE_NORMAL) { "Outra ligação em andamento." }
        val mono = AudioFormat.CHANNEL_IN_MONO
        val min = AudioRecord.getMinBufferSize(RATE, mono, PCM)
        check(min > 0) { "Microfone incompatível com o Live." }
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, mono, PCM, maxOf(min, FRAME * 8))
        val capture = LiveCapture(context.liveSilenceSeconds(), this, wave, listen)
        try {
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microfone indisponível." }
            while (true) {
                ensureActive()
                val count = capture.count
                val n = mic.read(capture.samples, count, FRAME - count % FRAME, AudioRecord.READ_NON_BLOCKING)
                check(n >= 0) { "Erro ao gravar o áudio." }
                if (n == 0) {
                    delay(10)
                    continue
                }
                if (count % FRAME == 0) check(manager.mode == AudioManager.MODE_NORMAL) { "Outra ligação em andamento." }
                if (capture.accept(n)) break
            }
        } finally {
            mic.release()
        }
        capture.finish()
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
