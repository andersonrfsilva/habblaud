package br.com.xlinx.habblaud

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import org.jetbrains.skia.Image as SkiaImage
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.concurrent.TimeUnit

private const val FPS = 24
private val localMedia = listOf(
    "-v", "error", "-max_alloc", "134217728", "-protocol_whitelist", "file",
    "-format_whitelist", "mov,mp4,m4a,3gp,3g2,mj2,matroska,webm,avi,ogg,flv,mpeg,mpegts",
)

@Composable
internal fun ArtifactVideo(path: Path) {
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var playing by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var position by remember { mutableDoubleStateOf(0.0) }
    var duration by remember { mutableDoubleStateOf(0.0) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val requests = remember { Channel<Pair<Boolean, Double>>(Channel.CONFLATED) }

    LaunchedEffect(path) {
        try {
            withContext(Dispatchers.IO) {
                val info = probeVideo(path)
                duration = info.firstOrNull { it.startsWith("duration=") }?.substringAfter('=')
                    ?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 0.0
                val hasAudio = "codec_type=audio" in info
                requests.trySend(false to 0.0)
                requests.receiveAsFlow().collectLatest { (play, start) ->
                    playing = play
                    if (!play && frame != null && start == position) return@collectLatest
                    ended = false
                    message = null
                    try {
                        decodeVideo(path, start, play, hasAudio, { message = "Áudio indisponível" }) { image, time ->
                            frame = image
                            position = time
                        }
                        if (play) {
                            ended = true
                            playing = false
                        }
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        playing = false
                        message = "Não foi possível reproduzir o vídeo. Verifique o FFmpeg."
                    }
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            message = "Vídeo incompatível ou FFprobe indisponível."
        }
    }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val current = frame
            if (current != null) Image(current, "Vídeo", Modifier.fillMaxSize())
            else if (message == null) CircularProgressIndicator()
        }
        message?.let { Text(it) }
        if (frame != null) Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                requests.trySend(!playing to if (ended) 0.0 else position)
            }) { Text(if (playing) "Pausar" else "Reproduzir") }
            if (duration > 0) Slider(
                value = dragging ?: (position / duration).toFloat().coerceIn(0f, 1f),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let {
                        val last = (duration - 1.0 / FPS).coerceAtLeast(0.0)
                        requests.trySend(playing to (duration * it).coerceAtMost(last))
                    }
                    dragging = null
                },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Posição do vídeo" },
            )
        }
    }
}

private fun mediaProcess(command: List<String>) = ProcessBuilder(command)
    .redirectError(ProcessBuilder.Redirect.DISCARD).start()

// Process pipe reads aren't interruptible. Kill the writer before joining a cancelled reader.
private suspend fun <T> Process.readTimed(block: (InputStream) -> T): T = coroutineScope {
    val reader = async(Dispatchers.IO) { block(inputStream) }
    try {
        withTimeout(15_000) { reader.await() }
    } finally {
        if (!reader.isCompleted) toHandle().destroyForcibly()
    }
}

private suspend fun probeVideo(path: Path): List<String> {
    val probe = mediaProcess(listOf("ffprobe") + localMedia + listOf(
        "-show_entries", "stream=codec_type:format=duration", "-of", "default=nw=1", path.toString(),
    ))
    try {
        val info = probe.readTimed { it.readNBytes(8192).decodeToString().lines() }
        check(probe.waitFor(2, TimeUnit.SECONDS) && probe.exitValue() == 0 && "codec_type=video" in info)
        return info
    } finally {
        probe.destroyForcibly()
    }
}

private suspend fun decodeVideo(
    path: Path, start: Double, play: Boolean, hasAudio: Boolean,
    audioFailed: () -> Unit, display: (ImageBitmap, Double) -> Unit,
) {
    val input = localMedia + listOf("-threads", "2", "-ss", start.toString(), "-i", path.toString())
    val decoder = mediaProcess(listOf("ffmpeg", "-nostdin", "-filter_threads", "1", "-max_pixels", "16777216") + input + listOf(
        "-map", "0:V:0", "-vf", "fps=$FPS,scale=960:540:force_original_aspect_ratio=decrease",
        "-threads", "1", "-c:v", "bmp", "-f", "image2pipe", "pipe:1",
    ))
    var audio: Process? = null
    try {
        var epoch = 0L
        var index = 0L
        while (true) {
            val bytes = decoder.readTimed(::readBitmap) ?: break
            currentCoroutineContext().ensureActive()
            val elapsed = index * 1_000_000_000L / FPS
            if (index++ > 0 && System.nanoTime() - epoch > elapsed + 1_000_000_000L / FPS) continue
            val image = SkiaImage.makeFromEncoded(bytes).use { it.toComposeImageBitmap() }
            if (index == 1L) {
                if (play && hasAudio) {
                    try {
                        audio = mediaProcess(listOf("ffplay", "-nodisp", "-autoexit", "-vn", "-sn") + input)
                    } catch (_: java.io.IOException) {
                        audioFailed()
                    }
                }
                epoch = System.nanoTime()
            }
            delay((epoch + elapsed - System.nanoTime()) / 1_000_000L)
            currentCoroutineContext().ensureActive()
            audio?.let {
                if (!it.isAlive) {
                    if (it.exitValue() != 0) audioFailed()
                    audio = null
                }
            }
            display(image, start + elapsed / 1e9)
            if (!play) return
        }
        check(index > 0 && decoder.waitFor(2, TimeUnit.SECONDS) && decoder.exitValue() == 0)
        audio?.waitFor(300, TimeUnit.MILLISECONDS)
    } finally {
        audio?.destroyForcibly()
        decoder.destroyForcibly()
    }
}

private fun readBitmap(input: InputStream): ByteArray? {
    val header = input.readNBytes(6)
    if (header.isEmpty()) return null
    check(header.size == 6 && header[0] == 'B'.code.toByte() && header[1] == 'M'.code.toByte())
    val size = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(2)
    check(size in 54..(960 * 540 * 4 + 4096))
    val bytes = header.copyOf(size)
    check(input.readNBytes(bytes, 6, size - 6) == size - 6)
    return bytes
}
