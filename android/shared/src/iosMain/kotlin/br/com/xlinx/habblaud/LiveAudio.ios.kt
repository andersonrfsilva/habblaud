package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import br.com.xlinx.habblaud.data.HabblaudApi
import kotlinx.coroutines.CoroutineScope

@Composable
internal actual fun LiveVoiceSettings(api: HabblaudApi) = Unit

@Composable
internal actual fun rememberLiveStart(scope: CoroutineScope, onReady: () -> LiveCall?, onError: (String) -> Unit): (() -> Unit)? = null
