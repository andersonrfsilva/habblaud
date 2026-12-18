@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
package br.com.xlinx.habblaud

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.viewinterop.UIKitViewController
import br.com.xlinx.habblaud.data.HabblaudApi
import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.pause
import platform.AVKit.AVPlayerViewController
import platform.Foundation.*
import platform.PDFKit.*
import platform.darwin.NSObjectProtocol
import br.com.xlinx.habblaud.data.fileProtection
import platform.posix.memcpy

/** Prévia de artefatos (texto, Markdown, imagem, PDF, vídeo) do iPad e do Mac, como no Linux. */
internal val iosArtifactPreview: @Composable (HabblaudApi, String, String, () -> Unit) -> Unit = { api, key, name, unauthorized ->
    ArtifactPreviewContent<String>(
        api, key, name, unauthorized,
        withFile = ::withIosPreviewFile,
        readBytes = ::readPreviewBytes,
        image = { painter, label -> ZoomableArtifactImage(painter, label) },
        media = { kind, path -> if (kind == ArtifactKind.PDF) IosArtifactPdf(path) else IosArtifactVideo(path) },
    )
}

// Arquivo temporário só do app, com nome aleatório; apagado ao fechar a prévia, como no desktop.
private suspend fun withIosPreviewFile(limit: Int, fetch: suspend (PreviewWrite) -> Unit, display: suspend (String) -> Unit) = withContext(Dispatchers.IO) {
    val manager = NSFileManager.defaultManager
    val file = "${NSTemporaryDirectory().trimEnd('/')}/zaplaud-preview-${NSUUID().UUIDString}.tmp"
    try {
        check(manager.createFileAtPath(file, null, mapOf(NSFileProtectionKey to fileProtection))) { "Não foi possível criar a prévia." }
        val output = NSOutputStream.outputStreamToFileAtPath(file, false) ?: error("Não foi possível abrir a prévia.")
        output.open()
        try {
            check(output.streamError == null) { "Não foi possível abrir a prévia: ${output.streamError}" }
            var remaining = limit
            fetch { bytes, count ->
                if (count > remaining) throw PreviewTooLarge()
                require(count in 0..bytes.size)
                if (count > 0) bytes.usePinned { pinned ->
                    var offset = 0
                    while (offset < count) {
                        val written = output.write(pinned.addressOf(offset).reinterpret(), (count - offset).toULong())
                        check(written > 0) { "Não foi possível salvar a prévia: ${output.streamError}" }
                        offset += written.toInt()
                    }
                }
                remaining -= count
            }
        } finally {
            output.close()
        }
        display(file)
    } finally {
        withContext(NonCancellable) { manager.removeItemAtPath(file, null) }
    }
}

private fun readPreviewBytes(path: String): ByteArray {
    val data = NSData.dataWithContentsOfFile(path) ?: error("Não foi possível ler a prévia.")
    val size = data.length.toInt()
    return ByteArray(size).also { bytes -> if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) } }
}

@Composable
private fun IosArtifactPdf(path: String) {
    val document = remember(path) { PDFDocument(NSURL.fileURLWithPath(path)) }
    val total = remember(document) { document.pageCount.toInt() }
    if (total <= 0) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Não foi possível exibir este PDF.") }
        return
    }
    var view by remember(document) { mutableStateOf<PDFView?>(null) }
    var page by remember(document) { mutableIntStateOf(1) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        val pdf = view
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { pdf?.goToPreviousPage(null) }, enabled = pdf != null && page > 1) { Text("Anterior") }
            Text("$page / $total")
            TextButton(onClick = { pdf?.goToNextPage(null) }, enabled = pdf != null && page < total) { Text("Próxima") }
            TextButton(onClick = { pdf?.zoomOut(null) }, enabled = pdf != null) { Text("Reduzir") }
            TextButton(onClick = { pdf?.autoScales = true }, enabled = pdf != null) { Text("Ajustar") }
            TextButton(onClick = { pdf?.zoomIn(null) }, enabled = pdf != null) { Text("Ampliar") }
        }
        var observer by remember(document) { mutableStateOf<NSObjectProtocol?>(null) }
        UIKitView(
            factory = {
                PDFView().apply {
                    this.document = document
                    autoScales = true
                    displayMode = kPDFDisplaySinglePageContinuous
                    observer = NSNotificationCenter.defaultCenter.addObserverForName(PDFViewPageChangedNotification, this, NSOperationQueue.mainQueue) { _ ->
                        currentPage?.let { page = document.indexForPage(it).toInt() + 1 }
                    }
                    view = this
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = {
                observer?.let { o -> NSNotificationCenter.defaultCenter.removeObserver(o) }
                it.document = null
                view = null
            },
        )
    }
}

/** AVPlayerViewController traz reproduzir/pausar, busca e tela cheia nativos no iPad e no Mac. */
@Composable
private fun IosArtifactVideo(path: String) {
    UIKitViewController(
        factory = { AVPlayerViewController().apply { player = AVPlayer(uRL = NSURL.fileURLWithPath(path)) } },
        modifier = Modifier.fillMaxSize(),
        onRelease = { it.player?.pause(); it.player = null },
    )
}
