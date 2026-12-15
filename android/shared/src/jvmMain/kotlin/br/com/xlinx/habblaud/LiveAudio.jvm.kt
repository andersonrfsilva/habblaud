package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@Composable
internal actual fun rememberLiveStart(scope: CoroutineScope, onReady: () -> LiveCall?, onError: (String) -> Unit): (() -> Unit)? {
    return {
        onReady()?.let { call ->
            // O escopo da tela de leitura continua vivo quando o compositor troca de sessão.
            scope.launch(start = CoroutineStart.UNDISPATCHED) { call.run(DesktopLiveAudio()) }
        }
    }
}
