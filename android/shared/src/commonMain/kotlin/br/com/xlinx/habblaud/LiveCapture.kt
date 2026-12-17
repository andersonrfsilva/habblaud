package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.MESSAGE_TEXT_LIMIT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlin.math.abs

internal const val RATE = 16_000
internal const val FRAME = RATE / 50 // 20 ms
internal const val LEVELS_PER_SECOND = 20
private const val MAX_PCM_BLOCKS = 3

internal fun pcmLevel(samples: ShortArray, start: Int, end: Int): Int {
    var sum = 0L
    for (i in start until end) sum += abs(samples[i].toInt())
    return (sum / (end - start)).toInt()
}

internal class VoiceGate(silenceSeconds: Int) {
    private val quietFrames = silenceSeconds * RATE / FRAME
    private var noise = 80.0
    private var voiced = 0
    var quiet = 0
        private set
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
        return quiet >= quietFrames
    }

    // O limite do servidor vale por bloco, não por mensagem.
    fun roll(samples: ShortArray, count: Int, transcript: LiveTranscript): Int {
        if (start < 0) {
            if (count < samples.size) return count
            frames = 19 // mantém a pré-rolagem e o início de voz ainda não confirmado
            val kept = frames * FRAME
            samples.copyInto(samples, 0, count - kept, count)
            return kept
        }
        if (start > 0) {
            val kept = count - start
            samples.copyInto(samples, 0, start, count)
            start = 0
            return kept
        }
        if (count < samples.size && (count < 14 * RATE || quiet < 20)) return count
        transcript.append(samples, start, count)
        start = 0
        return 0
    }
}

// Uma única transcrição em voo. Só reaproveita o áudio integral seguido de silêncio.
internal class LiveTranscript(
    private val scope: CoroutineScope,
    private val listen: suspend (ByteArray) -> String,
    private val preview: (String) -> Unit,
) {
    private var pending: Deferred<String?>? = null
    private var lastRequest = 0
    private var covered = -1
    private val prefix = StringBuilder()
    private val outstanding = MutableStateFlow(0)
    var captureLimited = false
        private set

    fun append(samples: ShortArray, start: Int, end: Int) {
        check(!captureLimited)
        captureLimited = outstanding.updateAndGet { it + 1 } >= MAX_PCM_BLOCKS
        val previous = pending
        val block = pcm(samples, start, end)
        pending = scope.async {
            try {
                previous?.join()
                val text = listen(block).trim()
                if (text.isNotEmpty()) {
                    if (prefix.isNotEmpty()) prefix.append(' ')
                    prefix.append(text)
                    check(prefix.length <= MESSAGE_TEXT_LIMIT)
                    preview(prefix.toString())
                }
                null
            } finally {
                outstanding.update { it - 1 }
            }
        }
        covered = -1
        lastRequest = 0
    }

    private fun combined(text: String): String =
        if (prefix.isEmpty()) text else "$prefix ${text.trim()}".trimEnd()

    fun update(samples: ShortArray, start: Int, end: Int, quiet: Int) {
        if (start < 0 || end <= quiet * FRAME || pending?.isActive == true) return
        val spokenEnd = end - quiet * FRAME
        if (quiet >= 20) {
            if (covered == spokenEnd) return
            covered = spokenEnd
        } else {
            if (quiet != 0 || end - maxOf(start, lastRequest) < 3 * RATE) return
            covered = -1
        }
        lastRequest = end
        val pcm = pcm(samples, start, end)
        pending = scope.async {
            try {
                listen(pcm).also { preview(combined(it)) }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null // Uma prévia indisponível não descarta a fala.
            }
        }
    }

    suspend fun finish(samples: ShortArray, start: Int, end: Int, quiet: Int): String {
        if (start < 0) return ""
        val result = pending?.await()
        if (end <= quiet * FRAME) return prefix.toString()
        if (covered == end - quiet * FRAME && !result.isNullOrBlank()) return combined(result)
        return combined(listen(pcm(samples, start, end)))
    }

    private fun pcm(samples: ShortArray, start: Int, end: Int): ByteArray {
        val bytes = ByteArray((end - start) * 2)
        for (i in start until end) {
            val sample = samples[i].toInt()
            bytes[(i - start) * 2] = sample.toByte()
            bytes[(i - start) * 2 + 1] = (sample shr 8).toByte()
        }
        return bytes
    }
}

internal class LiveCapture(
    silenceSeconds: Int, scope: CoroutineScope, private val wave: VoiceWave, listen: suspend (ByteArray) -> String,
) {
    val samples = ShortArray(RATE * 20)
    var count = 0
        private set
    private var nextLevel = RATE / LEVELS_PER_SECOND
    private val gate = VoiceGate(silenceSeconds)
    private val transcript = LiveTranscript(scope, listen) { wave.partial = it }

    suspend fun accept(n: Int): Boolean {
        count += n
        if (count % FRAME != 0) return false
        if (wave.stopRequested) return true
        val level = pcmLevel(samples, count - FRAME, count)
        if (count >= nextLevel) {
            wave.add(level)
            nextLevel += RATE / LEVELS_PER_SECOND
        }
        if (gate.finished(level)) return true
        val kept = gate.roll(samples, count, transcript)
        if (kept != count) {
            count = kept
            nextLevel = count + RATE / LEVELS_PER_SECOND
        } else {
            transcript.update(samples, gate.start, count, gate.quiet)
        }
        if (!transcript.captureLimited) return false
        wave.captureLimited = true
        return true
    }

    suspend fun finish(): String {
        wave.transcribing = true
        // Envio manual antes de a voz ser reconhecida no ruído: transcreve tudo o que foi captado.
        // Captação em silêncio (parar sem falar, inclusive nas anotações) continua sem texto.
        val start = if (gate.start < 0 && wave.stopRequested && count > 0 && pcmLevel(samples, 0, count) > 120) 0 else gate.start
        return transcript.finish(samples, start, count, gate.quiet)
    }
}
