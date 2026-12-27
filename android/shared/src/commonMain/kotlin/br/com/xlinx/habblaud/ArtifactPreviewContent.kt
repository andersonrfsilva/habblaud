package br.com.xlinx.habblaud

import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import br.com.xlinx.habblaud.data.chatFlavour
import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.IMAGE_MAX_BYTES
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation

internal enum class ArtifactKind(val limit: Int) {
    TEXT(2 * 1024 * 1024), MARKDOWN(TEXT.limit), IMAGE(IMAGE_MAX_BYTES), PDF(100 * 1024 * 1024), VIDEO(512 * 1024 * 1024)
}

internal fun artifactKind(name: String) = when (name.substringAfterLast('.').lowercase()) {
    "png", "jpg", "jpeg", "webp", "gif", "bmp", "svg" -> ArtifactKind.IMAGE
    "pdf" -> ArtifactKind.PDF
    "mp4", "m4v", "mov", "mkv", "webm" -> ArtifactKind.VIDEO
    "md", "markdown" -> ArtifactKind.MARKDOWN
    "txt", "log", "csv", "tsv", "json", "jsonl", "xml", "html", "htm", "css", "js", "ts",
    "jsx", "tsx", "kt", "kts", "py", "sh", "sql", "yaml", "yml", "toml", "ini", "java", "go", "rs", "c", "cpp",
    "h", "diff", "patch", "readme", "license", "dockerfile" -> ArtifactKind.TEXT
    else -> null
}

internal class PreviewTooLarge : Exception()

/** Escreve um bloco baixado no arquivo temporário da prévia. */
internal typealias PreviewWrite = suspend (ByteArray, Int) -> Unit

/**
 * Prévia comum a todas as plataformas. [withFile] baixa para um arquivo temporário respeitando o limite,
 * chama `display` e apaga o arquivo ao terminar; PDF e vídeo ficam com a plataforma em [media].
 */
@Composable
internal fun <F : Any> ArtifactPreviewContent(
    api: HabblaudApi, key: String, name: String, unauthorized: () -> Unit,
    withFile: suspend (limit: Int, fetch: suspend (PreviewWrite) -> Unit, display: suspend (F) -> Unit) -> Unit,
    readBytes: (F) -> ByteArray,
    image: @Composable (Painter, String) -> Unit,
    media: @Composable (ArtifactKind, F) -> Unit,
    scrollbar: (@Composable BoxScope.(LazyListState) -> Unit)? = null,
) {
    val kind = artifactKind(name)
    if (kind == null) Text("Sem prévia para este formato. Use Baixar para salvar o arquivo.")
    else key(api, key, name) {
        val density = LocalDensity.current
        val gifFactory = LocalMarkdownGifFactory.current
        var path by remember { mutableStateOf<F?>(null) }
        var picture by remember { mutableStateOf<Painter?>(null) }
        var text by remember { mutableStateOf<List<String>?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var percent by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            try {
                withFile(kind.limit, { write ->
                    api.downloadKey(key, write) { received, total ->
                        if (total != null && total > kind.limit) throw PreviewTooLarge()
                        if (total != null && total > 0) percent = (received * 100 / total).toInt()
                    }
                }) { file ->
                    when (kind) {
                        ArtifactKind.IMAGE -> picture = requireNotNull(decodeChatImage(readBytes(file), name.endsWith(".svg", true), density, gifFactory))
                        ArtifactKind.TEXT, ArtifactKind.MARKDOWN -> {
                            val content = readBytes(file).decodeToString(throwOnInvalidSequence = true)
                            require('\u0000' !in content)
                            text = if (kind == ArtifactKind.MARKDOWN) {
                                if (content.lineSequence().drop(50_000).any()) throw PreviewTooLarge()
                                listOf(markdownImageLinks(content.removePrefix("\uFEFF")))
                            } else buildList {
                                for (line in content.lineSequence()) {
                                    if (size >= 50_000) throw PreviewTooLarge()
                                    if (line.length > 4096) addAll(line.chunked(4096)) else add(line)
                                }
                            }
                        }
                        ArtifactKind.PDF, ArtifactKind.VIDEO -> { path = file; awaitCancellation() }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: PreviewTooLarge) {
                val limit = fileSize(kind.limit.toLong()) + if (kind == ArtifactKind.TEXT || kind == ArtifactKind.MARKDOWN) " e 50 mil linhas" else ""
                error = "O limite de prévia é $limit. Use Baixar para salvar o arquivo."
            } catch (e: Exception) {
                if (e is ApiException && e.status == 401) unauthorized()
                error = when ((e as? ApiException)?.status) {
                    403 -> "Sem permissão para visualizar este arquivo."
                    404 -> "O arquivo não está mais disponível."
                    else -> "Não foi possível exibir a prévia deste arquivo."
                }
            }
        }
        val file = path
        val lines = text
        val painter = picture
        when {
            error != null -> Text(error.orEmpty())
            painter != null -> {
                if (painter is MarkdownGifPainter) LifecycleStartEffect(painter) {
                    painter.start()
                    onStopOrDispose { painter.stop() }
                }
                image(painter, name)
            }
            lines != null -> {
                val scroll = rememberLazyListState()
                Box(Modifier.fillMaxSize()) {
                    SelectionContainer { SelectionCopyHook();
                        LazyColumn(Modifier.fillMaxSize().padding(end = if (scrollbar == null) 0.dp else 14.dp), state = scroll) {
                            if (kind == ArtifactKind.MARKDOWN) item {
                                Markdown(
                                    lines.single(), flavour = chatFlavour,
                                    modifier = Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 800.dp).padding(16.dp),
                                    colors = markdownColor(text = MaterialTheme.colorScheme.onSurface),
                                    typography = chatMarkdownTypography(),
                                    components = remember(api) { conversationMarkdownComponents(api, null) },
                                )
                            } else items(lines.size) { Text(lines[it], fontFamily = FontFamily.Monospace) }
                        }
                    }
                    scrollbar?.invoke(this, scroll)
                }
            }
            file != null -> media(kind, file)
            else -> Text(if (percent == 0) "Carregando prévia…" else "Carregando prévia… $percent%")
        }
    }
}

/** Barras de rolagem (vertical, horizontal) da imagem ampliada; só o desktop tem. */
internal typealias ZoomScrollbars = @Composable BoxScope.(ScrollState, ScrollState) -> Unit

@Composable
internal fun ZoomableArtifactImage(painter: Painter, name: String, scrollbars: ZoomScrollbars? = null) {
    var zoom by remember { mutableIntStateOf(100) }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) { ZoomButtons(zoom) { zoom = it } }
        ZoomPicture(painter, name, zoom, fitPage = true, scrollbars)
    }
}

@Composable
internal fun ZoomButtons(zoom: Int, change: (Int) -> Unit) {
    TextButton(onClick = { change(zoom - 25) }, enabled = zoom > 50) { Text("Reduzir") }
    Text("$zoom%")
    TextButton(onClick = { change(zoom + 25) }, enabled = zoom < 300) { Text("Ampliar") }
}

@Composable
internal fun ZoomPicture(painter: Painter, label: String, zoom: Int, fitPage: Boolean, scrollbars: ZoomScrollbars? = null) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = if (fitPage) Alignment.Center else Alignment.TopCenter) {
        val vertical = rememberScrollState()
        val horizontal = rememberScrollState()
        val ratio = painter.intrinsicSize.height / painter.intrinsicSize.width
        val base = if (fitPage) minOf(maxWidth, maxHeight / ratio) else maxWidth
        val maxSide = with(LocalDensity.current) { 16000.toDp() }
        val width = minOf(base * (zoom / 100f), maxSide, maxSide / ratio)
        Box(Modifier.verticalScroll(vertical).horizontalScroll(horizontal)) {
            Image(painter, label, Modifier.size(width, width * ratio))
        }
        scrollbars?.invoke(this, vertical, horizontal)
    }
}
