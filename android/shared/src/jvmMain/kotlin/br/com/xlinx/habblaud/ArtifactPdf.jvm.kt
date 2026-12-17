package br.com.xlinx.habblaud

import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.file.Path
import org.jetbrains.skia.Image as SkiaImage

private const val PDF_SIDE = 2048
private val pdfProcess = Semaphore(1)

private suspend fun poppler(limit: Int, vararg command: String): ByteArray =
    pdfProcess.withPermit { readPoppler(limit, command) }

private suspend fun readPoppler(limit: Int, command: Array<out String>) = withContext(Dispatchers.IO) {
    val process = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).apply {
        environment()["LC_ALL"] = "C"
    }.start()
    try {
        process.outputStream.close()
        // A leitura do pipe não responde à interrupção. Matar o produtor libera o leitor.
        val output = async {
            val bytes = process.inputStream.use { it.readNBytes(limit + 1) }
            check(bytes.size <= limit && process.waitFor() == 0)
            bytes
        }
        withTimeoutOrNull(15_000) { output.await() } ?: error("Tempo esgotado")
    } finally {
        process.destroyForcibly()
    }
}

@Composable
internal fun ArtifactPdf(path: Path) {
    var total by remember(path) { mutableIntStateOf(0) }
    var page by remember(path) { mutableIntStateOf(1) }
    var zoom by remember(path) { mutableIntStateOf(100) }
    var bitmap by remember(path, page) { mutableStateOf<ImageBitmap?>(null) }
    var failure by remember(path, page) { mutableStateOf<String?>(null) }
    LaunchedEffect(path, page) {
        val number = page.toString()
        try {
            if (total == 0) {
                val info = poppler(256 * 1024, "pdfinfo", path.toString()).decodeToString()
                total = info.lineSequence().last { it.startsWith("Pages:") }
                    .substringAfter(':').trim().toInt().also { check(it > 0) }
            }
            val png = poppler(16 * 1024 * 1024, "pdftoppm", "-f", number, "-l", number,
                "-singlefile", "-scale-to", PDF_SIDE.toString(), "-png", path.toString())
            bitmap = withContext(Dispatchers.Default) {
                SkiaImage.makeFromEncoded(png).use {
                    check(it.width in 1..PDF_SIDE + 1 && it.height in 1..PDF_SIDE + 1)
                    it.toComposeImageBitmap()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            failure = "Falha ao abrir o PDF. Verifique a instalação do Poppler."
        } catch (_: Exception) {
            failure = "Não foi possível exibir esta página do PDF."
        }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (total > 0) {
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { page-- }, enabled = page > 1) { Text("Anterior") }
                Text("$page / $total")
                TextButton(onClick = { page++ }, enabled = page < total) { Text("Próxima") }
                ZoomButtons(zoom) { zoom = it }
            }
        }
        val image = bitmap
        if (image == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(failure ?: "Carregando PDF…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        } else key(image) {
            ZoomPicture(BitmapPainter(image), "Página $page de $total", zoom, fitPage = false, desktopZoomScrollbars)
        }
    }
}

private val desktopZoomScrollbars: ZoomScrollbars = { vertical, horizontal ->
    VerticalScrollbar(rememberScrollbarAdapter(vertical), Modifier.align(Alignment.CenterEnd))
    HorizontalScrollbar(rememberScrollbarAdapter(horizontal), Modifier.align(Alignment.BottomCenter))
}

@Composable
internal fun ArtifactImage(painter: Painter, name: String) = ZoomableArtifactImage(painter, name, desktopZoomScrollbars)
