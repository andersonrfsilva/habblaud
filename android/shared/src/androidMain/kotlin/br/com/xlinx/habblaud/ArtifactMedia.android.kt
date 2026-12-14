package br.com.xlinx.habblaud

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.io.IOException
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun PdfRenderer.Page.renderPreview(): BitmapPainter {
    require(width > 0 && height > 0)
    // Limita tanto a textura quanto a memória ARGB (16 MiB), inclusive em páginas estreitas.
    val scale = minOf(3072.0 / maxOf(width, height), kotlin.math.sqrt(4194304.0 / width / height))
    val bitmap = Bitmap.createBitmap(
        (width * scale).toInt().coerceAtLeast(1),
        (height * scale).toInt().coerceAtLeast(1),
        Bitmap.Config.ARGB_8888,
    )
    bitmap.eraseColor(Color.WHITE)
    render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    return BitmapPainter(bitmap.asImageBitmap())
}

@Composable
internal fun ArtifactPdf(path: Path) = key(path) {
    var index by remember { mutableIntStateOf(0) }
    var count by remember { mutableIntStateOf(0) }
    var painter by remember { mutableStateOf<BitmapPainter?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(path) {
        try {
            withContext(Dispatchers.IO) {
                ParcelFileDescriptor.open(path.toFile(), ParcelFileDescriptor.MODE_READ_ONLY).use { file ->
                    PdfRenderer(file).use { pdf ->
                        count = pdf.pageCount
                        require(count > 0)
                        snapshotFlow { index }.collect { page ->
                            painter = pdf.openPage(page).use { it.renderPreview() }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            failed = true
        } catch (_: RuntimeException) {
            failed = true
        }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            val current = painter
            when {
                failed -> Text("Não foi possível abrir o PDF.")
                current == null -> CircularProgressIndicator()
                else -> ArtifactImage(current, "Página ${index + 1} de $count")
            }
        }
        if (!failed && count > 1) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = painter != null && index > 0, onClick = {
                    painter = null
                    index--
                }) { Text("Anterior") }
                Text("${index + 1} / $count")
                TextButton(enabled = painter != null && index < count - 1, onClick = {
                    painter = null
                    index++
                }) { Text("Próxima") }
            }
        }
    }
}

@Composable
internal fun ArtifactVideo(path: Path) = key(path) {
    var view by remember { mutableStateOf<VideoView?>(null) }
    var ready by remember { mutableStateOf(false) }
    var showPlay by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(path) {
        onPauseOrDispose {
            view?.pause()
            view?.setMediaController(null)
            showPlay = true
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (failed) {
            Text("Não foi possível reproduzir o vídeo neste dispositivo.")
        } else {
            AndroidView(
                factory = { context ->
                    VideoView(context).apply {
                        view = this
                        setOnErrorListener { _, _, _ ->
                            failed = true
                            true
                        }
                        setOnPreparedListener { ready = true }
                        setOnCompletionListener {
                            setMediaController(null)
                            showPlay = true
                        }
                        setVideoURI(Uri.fromFile(path.toFile()))
                    }
                },
                onRelease = { video ->
                    view = null
                    video.setMediaController(null)
                    video.setOnPreparedListener(null)
                    video.setOnCompletionListener(null)
                    video.stopPlayback()
                },
            )
            if (!ready) {
                CircularProgressIndicator()
            } else if (showPlay) {
                Button(onClick = {
                    view?.let { video ->
                        video.setMediaController(MediaController(video.context))
                        video.start()
                        showPlay = false
                    }
                }) { Text("Reproduzir") }
            }
        }
    }
}
