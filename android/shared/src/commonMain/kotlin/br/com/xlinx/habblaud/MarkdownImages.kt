package br.com.xlinx.habblaud

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.IMAGE_MAX_BYTES
import br.com.xlinx.habblaud.data.imageBytes
import br.com.xlinx.habblaud.data.remoteImageBytes
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import kotlin.io.encoding.Base64

private const val IMAGE_CACHE_MAX_BYTES = 24 * 1024 * 1024
private const val IMAGE_MAX_PIXELS = 4096L * 4096
private const val CHAT_IMAGE_MAX_SIDE = 2048

// A composição e seus efeitos acessam o cache na thread da interface, como nos diagramas.
private val imageCache = mutableMapOf<Pair<HabblaudApi, String>, ByteArray>()
private var imageCacheBytes = 0

private fun removeCachedImage(key: Pair<HabblaudApi, String>) {
    imageCache.remove(key)?.let { imageCacheBytes -= it.size }
}

private fun cacheImage(key: Pair<HabblaudApi, String>, bytes: ByteArray) {
    if (bytes.size > IMAGE_CACHE_MAX_BYTES) return
    removeCachedImage(key)
    while (imageCacheBytes + bytes.size > IMAGE_CACHE_MAX_BYTES) removeCachedImage(imageCache.keys.first())
    imageCache[key] = bytes
    imageCacheBytes += bytes.size
}

internal expect fun imageDimensions(bytes: ByteArray): Pair<Int, Int>?
internal expect fun decodeChatRaster(bytes: ByteArray, width: Int, height: Int, maxSide: Int): ImageBitmap?

internal fun decodeChatImage(
    encoded: ByteArray,
    svg: Boolean,
    density: Density,
    gifFactory: ((ByteArray) -> MarkdownGifPainter?)?,
    maxSide: Int = Int.MAX_VALUE,
): Painter? {
    val decoded = if (svg) mermaidPainter(encoded, density) else {
        val (width, height) = imageDimensions(encoded) ?: return null
        if (width.toLong() * height > IMAGE_MAX_PIXELS) return null
        gifFactory?.invoke(encoded) ?: BitmapPainter(decodeChatRaster(encoded, width, height, maxSide) ?: return null)
    }
    return decoded.takeIf { painter ->
        painter.intrinsicSize.width.isFinite() && painter.intrinsicSize.width > 0 &&
            painter.intrinsicSize.height.isFinite() && painter.intrinsicSize.height > 0
    }
}

internal val LocalMarkdownGifFactory = staticCompositionLocalOf<((ByteArray) -> MarkdownGifPainter?)?> { null }
/** Abre o arquivo local na prévia ou, sem visualizador, na fila de downloads. */
internal val LocalMarkdownFileDownload = staticCompositionLocalOf<((String) -> Unit)?> { null }
internal val LocalMarkdownGifAutoplay = compositionLocalOf { true }

internal abstract class MarkdownGifPainter : Painter() {
    abstract fun start()
    abstract fun stop()
}

@Composable
internal fun MarkdownImages(text: String, api: HabblaudApi) {
    val images = remember(text) { markdownImages(text) }
    Column {
        images.forEach { (alt, dest) ->
            val kind = markdownImageKind(dest)
            if (kind != null) MarkdownImage(alt, dest, kind, api)
        }
    }
}

@Composable
private fun MarkdownImage(alt: String, dest: String, kind: ImageKind, api: HabblaudApi) {
    val key = api to dest
    var bytes by remember(key) { mutableStateOf(if (kind == ImageKind.DATA) null else imageCache[key]) }
    var loading by remember(key) { mutableStateOf(false) }
    var failed by remember(key) { mutableStateOf(false) }
    suspend fun load() {
        if (loading || bytes != null) return
        loading = true
        try {
            val loaded = when (kind) {
                ImageKind.DATA -> withContext(Dispatchers.Default) {
                    val start = dest.indexOf(',') + 1
                    if (dest.length - start > ((IMAGE_MAX_BYTES + 2) / 3) * 4) null
                    else Base64.Default.decode(dest.substring(start)).takeIf { it.isNotEmpty() && it.size <= IMAGE_MAX_BYTES }
                }
                ImageKind.HOST_FILE -> api.imageBytes(hostFilePath(dest))
                ImageKind.REMOTE -> remoteImageBytes(dest)
            }
            if (loaded != null) {
                if (kind != ImageKind.DATA) cacheImage(key, loaded)
                bytes = loaded
            } else {
                failed = true
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            failed = true
        } finally { loading = false }
    }
    LaunchedEffect(key) { if (bytes == null && kind != ImageKind.REMOTE) load() }
    val density = LocalDensity.current
    val gifFactory = LocalMarkdownGifFactory.current
    val autoplay = LocalMarkdownGifAutoplay.current
    // A new drawable starts on the first frame when the system disables animations.
    var decodedPainter by remember(key, autoplay) { mutableStateOf<Painter?>(null) }
    LaunchedEffect(key, bytes, density, gifFactory, autoplay) {
        val encoded = bytes ?: return@LaunchedEffect
        decodedPainter = try {
            withContext(Dispatchers.Default) {
                val svg = if (kind == ImageKind.DATA) dest.startsWith("data:image/svg+xml;", ignoreCase = true)
                    else dest.substringBefore('?').substringBefore('#').endsWith(".svg", ignoreCase = true)
                decodeChatImage(encoded, svg, density, gifFactory, CHAT_IMAGE_MAX_SIDE)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
        failed = decodedPainter == null
        if (failed) {
            if (kind != ImageKind.DATA && imageCache[key] === encoded) removeCachedImage(key)
            bytes = null
        }
    }
    val painter = decodedPainter
    if (painter != null) {
        var fullscreen by remember(key) { mutableStateOf(false) }
        val gif = painter as? MarkdownGifPainter
        var visible by remember(key) { mutableStateOf(false) }
        var playOnTap by remember(key, autoplay) { mutableStateOf(false) }
        if (gif != null && (fullscreen || visible && (autoplay || playOnTap))) {
            LifecycleStartEffect(gif) {
                gif.start()
                onStopOrDispose { gif.stop() }
            }
        }
        val visibility = if (gif == null) Modifier else Modifier.onGloballyPositioned {
            // Unlike window bounds, these bounds account for the conversation's clipping.
            visible = !it.boundsInRoot().isEmpty
        }
        val preview = if (gif == null && kind == ImageKind.HOST_FILE && LocalArtifactPreview.current != null) LocalMarkdownFileDownload.current else null
        Image(painter, contentDescription = alt, contentScale = ContentScale.Fit,
            modifier = Modifier.widthIn(max = with(density) { painter.intrinsicSize.width.toDp() }).fillMaxWidth()
                .aspectRatio(painter.intrinsicSize.width / painter.intrinsicSize.height)
                .then(visibility)
                .clickable {
                    if (preview != null) preview(hostFilePath(dest))
                    else if (gif != null && !autoplay && !playOnTap) playOnTap = true
                    else fullscreen = true
                })
        if (fullscreen) {
            var original by remember(painter) { mutableStateOf<Painter?>(null) }
            if (painter is BitmapPainter) LaunchedEffect(painter, bytes) {
                val encoded = bytes ?: return@LaunchedEffect
                original = withContext(Dispatchers.Default) {
                    try {
                        val (width, height) = imageDimensions(encoded) ?: return@withContext null
                        if (width.toLong() * height > IMAGE_MAX_PIXELS ||
                            (width.toFloat() == painter.intrinsicSize.width && height.toFloat() == painter.intrinsicSize.height)
                        ) return@withContext null
                        decodeChatRaster(encoded, width, height, Int.MAX_VALUE)?.let { BitmapPainter(it) }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        null
                    }
                }
            }
            MermaidFullscreen(original ?: painter, alt) { fullscreen = false }
        }
    } else if (failed || kind == ImageKind.REMOTE) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (failed) {
                Text(
                    stringResource(Res.string.image_failed),
                    modifier = Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val download = LocalMarkdownFileDownload.current
            if (failed && kind == ImageKind.HOST_FILE && download != null) {
                val view = LocalArtifactPreview.current != null
                val original = if (view) stringResource(Res.string.files_preview) else stringResource(Res.string.image_download_original_named, alt.ifBlank { hostFilePath(dest).substringAfterLast('/') })
                TextButton(onClick = { download(hostFilePath(dest)) }, modifier = Modifier.semantics { contentDescription = original }) {
                    Text(stringResource(if (view) Res.string.files_preview else Res.string.image_download_original))
                }
            }
            if (kind == ImageKind.REMOTE) {
                val scope = rememberCoroutineScope()
                TextButton(onClick = { scope.launch { load() } }, enabled = !loading && bytes == null) {
                    Text(stringResource(Res.string.image_load))
                }
            }
        }
    }
}
