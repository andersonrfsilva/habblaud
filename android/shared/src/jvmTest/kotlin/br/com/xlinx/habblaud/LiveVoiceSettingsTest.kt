package br.com.xlinx.habblaud

import java.util.UUID
import java.util.prefs.Preferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiveVoiceSettingsTest {
    @Test
    fun longCastKeysStayScopedAndCanReturnToGlobalVoice() {
        val node = Preferences.userRoot().node("zaplaud-test-${UUID.randomUUID()}")
        try {
            val prefs = DesktopVoicePreferences(node)
            val origin = "https://example.org"
            val cast = "a".repeat(Preferences.MAX_KEY_LENGTH)
            assertEquals("pf_dora" to 1f, prefs.voice(origin, cast))
            assertEquals(3, prefs.silenceSeconds())
            assertTrue(prefs.save(origin, null, "piper_faber", 1f, 1))
            assertTrue(prefs.save(origin, cast, "pm_santa", 1.25f, 5))
            val restored = DesktopVoicePreferences(node)
            assertEquals(5, restored.silenceSeconds())
            assertEquals("pm_santa" to 1.25f, restored.voice(origin, cast))
            assertEquals("piper_faber" to 1.25f, restored.voice("https://other.example.org", cast))
            assertEquals("piper_faber" to 1.25f, restored.voice(origin, cast + "b"))
            assertTrue(restored.save(origin, cast, null, 1.25f, 1))
            assertEquals("piper_faber" to 1.25f, prefs.voice(origin, cast))
            assertEquals(1, prefs.silenceSeconds())
        } finally {
            node.removeNode()
        }
    }
}
