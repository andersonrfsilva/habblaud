package br.com.xlinx.habblaud

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import br.com.xlinx.habblaud.data.HabblaudApi

@Composable
internal actual fun LiveVoiceSettings(api: HabblaudApi) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("live_voice", Context.MODE_PRIVATE) }
    LiveVoiceSettingsContent(
        api,
        globalVoice = { context.liveVoice(api.origin, null) },
        castVoice = { prefs.getString("${api.origin}:$it", null) },
        silenceSeconds = { context.liveSilenceSeconds() },
        play = { AndroidLiveAudio(context).play(it, { false }) {} },
    ) { cast, voice, speed, silence ->
        val key = cast?.let { "${api.origin}:$it" } ?: "voice"
        prefs.edit().putFloat("speed", speed).putInt("silenceSeconds", silence).putString(key, voice).apply()
        true
    }
}
