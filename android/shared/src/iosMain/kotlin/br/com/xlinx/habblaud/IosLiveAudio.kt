@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package br.com.xlinx.habblaud

import androidx.compose.runtime.snapshotFlow
import br.com.xlinx.habblaud.data.SessionItem
import br.com.xlinx.habblaud.data.storageHash
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.get
import kotlinx.cinterop.pointed
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.AVFAudio.*
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSUserDefaults
import platform.Foundation.dataWithBytes
import platform.Foundation.timeIntervalSince1970
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.resume

private const val PLAY_RATE = 24_000

internal class IosVoicePreferences(private val prefs: NSUserDefaults = NSUserDefaults.standardUserDefaults) {
    private fun key(origin: String, cast: String) = "live_cast_" + storageHash("$origin\u0000$cast")

    fun castVoice(origin: String, cast: String): String? = prefs.stringForKey(key(origin, cast))

    fun voice(origin: String, cast: String?): Pair<String, Float> {
        val voice = cast?.let { castVoice(origin, it) } ?: prefs.stringForKey("live_voice") ?: "pf_dora"
        val speed = prefs.objectForKey("live_speed")?.let { prefs.floatForKey("live_speed") }
            ?.takeIf { it in 0.75f..1.5f } ?: 1f
        return voice to speed
    }

    fun silenceSeconds(): Int =
        prefs.objectForKey("live_silence_seconds")?.let { prefs.integerForKey("live_silence_seconds").toInt() }
            ?.coerceIn(1, 5) ?: 3

    fun save(origin: String, cast: String?, voice: String?, speed: Float, silence: Int): Boolean {
        val key = cast?.let { key(origin, it) } ?: "live_voice"
        if (voice == null) prefs.removeObjectForKey(key) else prefs.setObject(voice, key)
        prefs.setFloat(speed, "live_speed")
        prefs.setInteger(silence.toLong(), "live_silence_seconds")
        return prefs.synchronize()
    }
}

// Chama de volta na thread principal; pede a permissão só quando ainda não foi decidida.
internal fun requestMicrophone(onResult: (Boolean) -> Unit) {
    val session = AVAudioSession.sharedInstance()
    when (session.recordPermission) {
        AVAudioSessionRecordPermissionGranted -> onResult(true)
        AVAudioSessionRecordPermissionDenied -> onResult(false)
        else -> session.requestRecordPermission { granted ->
            dispatch_async(dispatch_get_main_queue()) { onResult(granted) }
        }
    }
}

private fun activateSession() {
    val session = AVAudioSession.sharedInstance()
    check(session.setCategory(AVAudioSessionCategoryPlayAndRecord,
        AVAudioSessionCategoryOptionDefaultToSpeaker or AVAudioSessionCategoryOptionAllowBluetooth, null) &&
        session.setActive(true, null)) { "Áudio indisponível. Outro aplicativo pode estar usando o microfone." }
}

// Devolve o áudio aos outros apps; durante uma chamada Live a sessão só fecha quando ela termina.
internal fun releaseSession(force: Boolean = false) {
    if (force || LiveCall.current == null) {
        AVAudioSession.sharedInstance().setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, null)
    }
}

private fun now() = NSDate().timeIntervalSince1970

internal class IosLiveAudio : LiveAudio {
    override fun voice(item: SessionItem) = IosVoicePreferences().voice(item.key.origin, item.cast)

    override suspend fun record(wave: VoiceWave, listen: suspend (ByteArray) -> String): String {
        val granted = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { done -> requestMicrophone { done.resume(it) } }
        }
        check(granted) { "Microfone sem permissão. Libere o acesso em Ajustes > Privacidade > Microfone." }
        return withContext(Dispatchers.Default) {
            val capture = LiveCapture(IosVoicePreferences().silenceSeconds(), this, wave, listen)
            activateSession()
            val engine = AVAudioEngine()
            val input = engine.inputNode
            val source = input.outputFormatForBus(0u)
            check(source.sampleRate > 0 && source.channelCount > 0u) {
                "Microfone indisponível. Verifique o dispositivo e a permissão de gravação."
            }
            // O servidor espera PCM 16 kHz, mono, 16 bits little-endian.
            val target = checkNotNull(AVAudioFormat(AVAudioPCMFormatInt16, RATE.toDouble(), 1u, true))
            val converter = checkNotNull(AVAudioConverter(source, target)) { "Microfone incompatível com o Live." }
            val chunks = Channel<ShortArray>(Channel.UNLIMITED)
            input.installTapOnBus(0u, 4096u, source) { buffer, _ ->
                if (buffer == null) return@installTapOnBus
                val capacity = (buffer.frameLength.toDouble() * RATE / source.sampleRate).toUInt() + 32u
                val out = AVAudioPCMBuffer(target, capacity)
                var fed = false
                converter.convertToBuffer(out, null) { _, status ->
                    if (fed) {
                        status?.pointed?.value = AVAudioConverterInputStatus_NoDataNow
                        null
                    } else {
                        fed = true
                        status?.pointed?.value = AVAudioConverterInputStatus_HaveData
                        buffer
                    }
                }
                val n = out.frameLength.toInt()
                val data = out.int16ChannelData?.get(0) ?: return@installTapOnBus
                if (n > 0) chunks.trySend(ShortArray(n) { data[it] })
            }
            try {
                engine.prepare()
                check(engine.startAndReturnError(null)) {
                    "Microfone indisponível. Verifique o dispositivo e a permissão de gravação."
                }
                record@ while (true) {
                    val chunk = chunks.receive()
                    var offset = 0
                    while (offset < chunk.size) {
                        ensureActive()
                        val n = minOf(chunk.size - offset, FRAME - capture.count % FRAME)
                        chunk.copyInto(capture.samples, capture.count, offset, offset + n)
                        offset += n
                        if (capture.accept(n)) break@record
                    }
                }
            } finally {
                input.removeTapOnBus(0u)
                engine.stop()
                chunks.close()
                releaseSession()
            }
            capture.finish()
        }
    }

    override suspend fun play(pcm: ByteArray, paused: () -> Boolean, onLevel: suspend (Int) -> Unit) =
        withContext(Dispatchers.Main) {
            require(pcm.isNotEmpty() && pcm.size % 2 == 0 && pcm.size <= 1_440_000) { "Áudio inválido." }
            activateSession()
            val wav = wave(pcm)
            val data = wav.usePinned { NSData.dataWithBytes(it.addressOf(0), wav.size.toULong()) }
            val player = checkNotNull(AVAudioPlayer(data, null)) { "Erro ao carregar o áudio." }
            val samples = ShortArray(pcm.size / 2) {
                ((pcm[it * 2].toInt() and 0xff) or (pcm[it * 2 + 1].toInt() shl 8)).toShort()
            }
            try {
                check(player.prepareToPlay()) { "Erro ao carregar o áudio." }
                ensureActive()
                if (paused()) snapshotFlow { paused() }.first { !it }
                check(player.play()) { "Erro ao reproduzir o áudio." }
                val interval = PLAY_RATE / LEVELS_PER_SECOND
                var lastHead = 0
                var deadline = now() + pcm.size / 48_000.0 + 2
                while (true) {
                    if (paused()) {
                        player.pause()
                        onLevel(0)
                        val since = now()
                        snapshotFlow { paused() }.first { !it }
                        deadline += now() - since
                        check(player.play()) { "Erro ao reproduzir o áudio." }
                    }
                    // Ao terminar, o AVAudioPlayer volta currentTime para zero e deixa de tocar.
                    val head = if (player.playing) (player.currentTime * PLAY_RATE).toInt().coerceIn(0, samples.size)
                        else samples.size
                    if (head > lastHead && (head / interval > lastHead / interval || head == samples.size)) {
                        onLevel(pcmLevel(samples, lastHead, head))
                        lastHead = head
                    }
                    if (head == samples.size) break
                    check(now() < deadline) { "Tempo esgotado ao reproduzir o áudio." }
                    delay(15)
                }
            } finally {
                player.stop()
                releaseSession()
            }
        }

    // Cabeçalho WAV mínimo: PCM 24 kHz, mono, 16 bits, como o servidor envia.
    private fun wave(pcm: ByteArray): ByteArray {
        val out = ByteArray(44 + pcm.size)
        fun text(at: Int, value: String) = value.forEachIndexed { i, c -> out[at + i] = c.code.toByte() }
        fun int(at: Int, value: Int, bytes: Int) = repeat(bytes) { out[at + it] = (value shr (8 * it)).toByte() }
        text(0, "RIFF"); int(4, 36 + pcm.size, 4); text(8, "WAVE")
        text(12, "fmt "); int(16, 16, 4); int(20, 1, 2); int(22, 1, 2)
        int(24, PLAY_RATE, 4); int(28, PLAY_RATE * 2, 4); int(32, 2, 2); int(34, 16, 2)
        text(36, "data"); int(40, pcm.size, 4)
        pcm.copyInto(out, 44)
        return out
    }
}
