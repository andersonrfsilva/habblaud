package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@Composable
internal actual fun rememberLiveStart(onReady: () -> LiveCall?, onError: (String) -> Unit): (() -> Unit)? {
    val scope = rememberCoroutineScope()
    return {
        onReady()?.let { call ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) { call.run(DesktopLiveAudio()) }
        }
    }
}
