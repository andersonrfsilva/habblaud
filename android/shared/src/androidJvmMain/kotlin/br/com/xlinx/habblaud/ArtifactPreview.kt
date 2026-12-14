package br.com.xlinx.habblaud

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.IMAGE_MAX_BYTES
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import kotlinx.coroutines.*
import java.nio.file.Files
import java.nio.file.Path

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

// A prévia nunca publica na pasta Downloads, nem usa o nome enviado pelo servidor como caminho.
internal suspend fun withPreviewFile(
    limit: Int,
    fetch: suspend (write: suspend (ByteArray, Int) -> Unit) -> Unit,
    directory: Path? = null,
    display: suspend (Path) -> Unit,
) = withContext(Dispatchers.IO) {
    val file = if (directory == null) Files.createTempFile("zaplaud-preview-", ".tmp")
        else Files.createTempFile(directory, "zaplaud-preview-", ".tmp")
    try {
        Files.newOutputStream(file).use { out ->
            var remaining = limit
            fetch { bytes, count ->
                if (count > remaining) throw PreviewTooLarge()
                out.write(bytes, 0, count)
                remaining -= count
            }
        }
        display(file)
    } finally {
        Files.deleteIfExists(file)
    }
}

@Composable
internal fun ArtifactPreview(
    api: HabblaudApi, key: String, name: String, unauthorized: () -> Unit,
    directory: Path? = null,
    scrollbar: (@Composable BoxScope.(LazyListState) -> Unit)? = null,
) {
    val kind = artifactKind(name)
    if (kind == null) Text("Sem prévia para este formato. Use Baixar para salvar o arquivo.")
    else key(api, key, name) {
        val density = LocalDensity.current
        val gifFactory = LocalMarkdownGifFactory.current
        var path by remember { mutableStateOf<Path?>(null) }
        var image by remember { mutableStateOf<Painter?>(null) }
        var text by remember { mutableStateOf<List<String>?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var percent by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            try {
                withPreviewFile(kind.limit, { write ->
                    api.downloadKey(key, write) { received, total ->
                        if (total != null && total > kind.limit) throw PreviewTooLarge()
                        if (total != null && total > 0) percent = (received * 100 / total).toInt()
                    }
                }, directory) { file ->
                    when (kind) {
                        ArtifactKind.IMAGE -> image = requireNotNull(decodeChatImage(Files.readAllBytes(file), name.endsWith(".svg", true), density, gifFactory))
                        ArtifactKind.TEXT, ArtifactKind.MARKDOWN -> {
                            val content = Files.readAllBytes(file).decodeToString(throwOnInvalidSequence = true)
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
        val painter = image
        when {
            error != null -> Text(error.orEmpty())
            painter != null -> {
                if (painter is MarkdownGifPainter) LifecycleStartEffect(painter) {
                    painter.start()
                    onStopOrDispose { painter.stop() }
                }
                ArtifactImage(painter, name)
            }
            lines != null -> {
                val scroll = rememberLazyListState()
                Box(Modifier.fillMaxSize()) {
                    SelectionContainer {
                        LazyColumn(Modifier.fillMaxSize().padding(end = if (scrollbar == null) 0.dp else 14.dp), state = scroll) {
                            if (kind == ArtifactKind.MARKDOWN) item {
                                Markdown(
                                    lines.single(),
                                    modifier = Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 800.dp).padding(16.dp),
                                    colors = markdownColor(text = MaterialTheme.colorScheme.onSurface),
                                    typography = chatMarkdownTypography(),
                                    dimens = chatMarkdownDimens(),
                                    components = remember(api) { conversationMarkdownComponents(api, null) },
                                )
                            } else items(lines.size) { Text(lines[it], fontFamily = FontFamily.Monospace) }
                        }
                    }
                    scrollbar?.invoke(this, scroll)
                }
            }
            file != null && kind == ArtifactKind.PDF -> ArtifactPdf(file)
            file != null -> ArtifactVideo(file)
            else -> Text(if (percent == 0) "Carregando prévia…" else "Carregando prévia… $percent%")
        }
    }
}
