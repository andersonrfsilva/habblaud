package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import br.com.xlinx.habblaud.data.HabblaudApi

@Composable
internal actual fun LiveVoiceSettings(api: HabblaudApi) = Unit

@Composable
internal actual fun rememberLiveStart(onReady: () -> LiveCall?, onError: (String) -> Unit): (() -> Unit)? = null
