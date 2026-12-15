package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberLiveAudio(onReady: (LiveAudio) -> Unit, onError: (String) -> Unit): (() -> Unit)? = null
