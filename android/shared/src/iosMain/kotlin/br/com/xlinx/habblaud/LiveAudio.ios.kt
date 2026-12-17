package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import br.com.xlinx.habblaud.data.HabblaudApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@Composable
internal actual fun LiveVoiceSettings(api: HabblaudApi) {
    val prefs = remember { IosVoicePreferences() }
    LiveVoiceSettingsContent(
        api,
        globalVoice = { prefs.voice(api.origin, null) },
        castVoice = { prefs.castVoice(api.origin, it) },
        silenceSeconds = prefs::silenceSeconds,
        play = { IosLiveAudio().play(it, { false }) {} },
    ) { cast, voice, speed, silence -> prefs.save(api.origin, cast, voice, speed, silence) }
}

@Composable
internal actual fun rememberLiveStart(scope: CoroutineScope, onReady: () -> LiveCall?, onError: (String) -> Unit): (() -> Unit)? {
    return {
        onReady()?.let { call ->
            // O escopo da tela de leitura continua vivo quando o compositor troca de sessão.
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    call.run(IosLiveAudio())
                } finally {
                    releaseSession(force = true)
                }
            }
        }
    }
}
