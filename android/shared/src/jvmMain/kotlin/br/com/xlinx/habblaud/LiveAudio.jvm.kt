package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberLiveStart(onReady: () -> LiveCall?, onError: (String) -> Unit): (() -> Unit)? = null
