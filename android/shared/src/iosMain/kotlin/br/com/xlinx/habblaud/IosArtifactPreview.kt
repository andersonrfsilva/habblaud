package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import br.com.xlinx.habblaud.data.HabblaudApi

/** Prévia de artefatos (PDF, vídeo, texto, imagem) do iPad e do Mac; null = só download. */
internal val iosArtifactPreview: (@Composable (HabblaudApi, String, String, () -> Unit) -> Unit)? = null
