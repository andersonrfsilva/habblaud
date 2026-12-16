package br.com.xlinx.habblaud

import androidx.compose.runtime.snapshotFlow
import br.com.xlinx.habblaud.data.SessionItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

internal class DesktopLiveAudio : LiveAudio {
    override fun voice(item: SessionItem) = desktopLiveVoice(item.key.origin, item.cast)

    override suspend fun record(wave: VoiceWave, listen: suspend (ByteArray) -> String): String = withContext(Dispatchers.IO) {
        val capture = LiveCapture(desktopSilenceSeconds(), this, wave, listen)
        audioProcess(recording = true) { mic ->
            val frame = ByteArray(320 * 2)
            val samples = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            do {
                ensureActive()
                check(mic.inputStream.readNBytes(frame, 0, frame.size) == frame.size) {
                    "Microfone indisponível. Verifique o dispositivo e a permissão de gravação."
                }
                samples.rewind()
                samples.get(capture.samples, capture.count, 320)
            } while (!capture.accept(320))
        }
        capture.finish()
    }

    override suspend fun play(pcm: ByteArray, paused: () -> Boolean, onLevel: suspend (Int) -> Unit) = withContext(Dispatchers.IO) {
        require(pcm.isNotEmpty() && pcm.size % 2 == 0 && pcm.size <= 1_440_000) { "Áudio inválido." }
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        audioProcess(recording = false) { player ->
            player.outputStream.use { output ->
                // Pace the pipe: the OS buffer alone can swallow seconds of audio before a pause.
                var next = System.nanoTime()
                for (start in 0 until samples.limit() step 1200) {
                    ensureActive()
                    if (paused()) {
                        onLevel(0)
                        snapshotFlow { paused() }.first { !it }
                        next = System.nanoTime()
                    }
                    val end = minOf(start + 1200, samples.limit())
                    output.write(pcm, start * 2, (end - start) * 2)
                    output.flush()
                    onLevel(pcmLevel(samples, start, end))
                    next += (end - start) * 1_000_000_000L / 24_000
                    val remaining = next - System.nanoTime()
                    if (remaining > 0) delay(remaining / 1_000_000) else next = System.nanoTime()
                }
            }
            check(player.waitFor(2, TimeUnit.SECONDS)) { "Tempo esgotado ao reproduzir o áudio." }
            check(player.exitValue() == 0) { "Erro ao reproduzir o áudio." }
        }
    }

    private suspend fun audioProcess(recording: Boolean, block: suspend (Process) -> Unit) = coroutineScope {
        ensureActive()
        val mac = System.getProperty("os.name").startsWith("Mac")
        val rate = if (recording) 16_000 else 24_000
        val command = if (mac) {
            val name = if (recording) "rec" else "play"
            val tool = listOf("/opt/homebrew/bin/$name", "/usr/local/bin/$name").firstOrNull { File(it).canExecute() }
                ?: name
            listOf(tool, "-q", "--buffer", "960", "-t", "raw", "-e", "signed-integer", "-b", "16", "-L",
                "-c", "1", "-r", rate.toString(), "-")
        } else {
            listOf(if (recording) "parec" else "pacat", "--raw", "--format=s16le", "--channels=1",
                "--rate=$rate", "--latency-msec=40")
        }
        val process = try {
            ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        } catch (e: IOException) {
            val install = if (mac) "Instale o SoX com brew install sox." else "Instale os utilitários do PulseAudio (parec e pacat)."
            throw IOException("Não foi possível iniciar ${command.first()}. $install", e)
        }
        try {
            async(Dispatchers.IO) {
                try {
                    block(process)
                } catch (e: Exception) {
                    // Pausar mata o processo e pode destravar o pipe com EOF ou IOException.
                    ensureActive()
                    throw e
                }
            }.await()
        } finally {
            // Kill without closing the Java streams first: a blocked read/write holds their lock.
            if (process.isAlive) process.toHandle().destroyForcibly()
            process.waitFor()
            process.inputStream.close()
            process.outputStream.close()
        }
    }
}
