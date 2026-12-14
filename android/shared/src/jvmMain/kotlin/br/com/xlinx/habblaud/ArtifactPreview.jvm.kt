package br.com.xlinx.habblaud

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import br.com.xlinx.habblaud.data.HabblaudApi

val desktopArtifactPreview: @Composable (HabblaudApi, String, String, () -> Unit) -> Unit = { api, key, name, unauthorized ->
    ArtifactPreview(api, key, name, unauthorized) { scroll ->
        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd))
    }
}
