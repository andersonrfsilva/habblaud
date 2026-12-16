package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import br.com.xlinx.habblaud.data.HabblaudApi
import java.io.File

internal fun sweepAndroidPreviews(cache: File) {
    val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
    cache.listFiles { file ->
        file.name.startsWith("zaplaud-preview-") && file.name.endsWith(".tmp") &&
            file.isFile && file.lastModified() in 1 until cutoff
    }?.forEach { it.delete() }
}

val androidArtifactPreview: @Composable (HabblaudApi, String, String, () -> Unit) -> Unit = { api, key, name, unauthorized ->
    ArtifactPreview(api, key, name, unauthorized, LocalContext.current.cacheDir.toPath())
}

@Composable
internal fun ArtifactImage(painter: Painter, name: String) {
    ZoomableImage(painter, name, Modifier.clipToBounds())
}
