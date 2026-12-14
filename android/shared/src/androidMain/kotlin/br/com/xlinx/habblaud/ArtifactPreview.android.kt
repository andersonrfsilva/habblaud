package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import br.com.xlinx.habblaud.data.HabblaudApi

val androidArtifactPreview: @Composable (HabblaudApi, String, String, () -> Unit) -> Unit = { api, key, name, unauthorized ->
    ArtifactPreview(api, key, name, unauthorized, LocalContext.current.cacheDir.toPath())
}

@Composable
internal fun ArtifactImage(painter: Painter, name: String) {
    ZoomableImage(painter, name, Modifier.clipToBounds())
}
