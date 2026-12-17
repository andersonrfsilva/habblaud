package br.com.xlinx.habblaud

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import br.com.xlinx.habblaud.data.HabblaudApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

// A prévia nunca publica na pasta Downloads, nem usa o nome enviado pelo servidor como caminho.
internal suspend fun withPreviewFile(
    limit: Int,
    fetch: suspend (write: PreviewWrite) -> Unit,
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
) = ArtifactPreviewContent<Path>(
    api, key, name, unauthorized,
    withFile = { limit, fetch, display -> withPreviewFile(limit, fetch, directory, display) },
    readBytes = Files::readAllBytes,
    image = { painter, label -> ArtifactImage(painter, label) },
    media = { kind, file -> if (kind == ArtifactKind.PDF) ArtifactPdf(file) else ArtifactVideo(file) },
    scrollbar = scrollbar,
)
