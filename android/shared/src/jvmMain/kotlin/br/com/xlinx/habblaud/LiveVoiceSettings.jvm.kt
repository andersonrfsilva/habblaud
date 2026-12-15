package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.settingsNode
import br.com.xlinx.habblaud.data.storageHash
import java.util.prefs.BackingStoreException
import java.util.prefs.Preferences

internal class DesktopVoicePreferences(private val prefs: Preferences = settingsNode) {
    private fun key(origin: String, cast: String) = "live_cast_" + storageHash("$origin\u0000$cast")

    fun castVoice(origin: String, cast: String): String? = prefs.get(key(origin, cast), null)

    fun voice(origin: String, cast: String?): Pair<String, Float> {
        val voice = cast?.let { castVoice(origin, it) } ?: prefs.get("live_voice", "pf_dora")
        val speed = prefs.getFloat("live_speed", 1f).takeIf { it in 0.75f..1.5f } ?: 1f
        return voice to speed
    }

    fun silenceSeconds() = prefs.getInt("live_silence_seconds", 3).coerceIn(1, 5)

    fun save(origin: String, cast: String?, voice: String?, speed: Float, silence: Int): Boolean {
        val key = cast?.let { key(origin, it) } ?: "live_voice"
        if (voice == null) prefs.remove(key) else prefs.put(key, voice)
        prefs.putFloat("live_speed", speed)
        prefs.putInt("live_silence_seconds", silence)
        return try {
            prefs.flush()
            true
        } catch (_: BackingStoreException) {
            false
        }
    }
}

internal fun desktopLiveVoice(origin: String, cast: String?): Pair<String, Float> =
    DesktopVoicePreferences().voice(origin, cast)

internal fun desktopSilenceSeconds(): Int = DesktopVoicePreferences().silenceSeconds()

@Composable
internal actual fun LiveVoiceSettings(api: HabblaudApi) {
    val prefs = remember { DesktopVoicePreferences() }
    LiveVoiceSettingsContent(
        api,
        globalVoice = { prefs.voice(api.origin, null) },
        castVoice = { prefs.castVoice(api.origin, it) },
        silenceSeconds = prefs::silenceSeconds,
        play = { DesktopLiveAudio().play(it, { false }) {} },
    ) { cast, voice, speed, silence -> prefs.save(api.origin, cast, voice, speed, silence) }
}
