package br.com.xlinx.habblaud

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LivePanelInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun audioChangesWaveAndControlsFollowThePhase() {
        val phase = mutableStateOf(Res.string.live_listening)
        val wave = VoiceWave()
        var stopped = false
        compose.setContent {
            MaterialTheme {
                LivePanel(phase.value, wave,
                    onPause = { phase.value = Res.string.live_paused },
                    onResume = { phase.value = Res.string.live_listening },
                    onSkip = { phase.value = Res.string.live_waiting },
                    onStop = { stopped = true })
            }
        }
        val silence = compose.onRoot().captureToImage().asAndroidBitmap()
        runBlocking { repeat(47) { wave.add((it % 8) * 600) } }
        val voice = compose.onRoot().captureToImage().asAndroidBitmap()
        assertFalse(silence.sameAs(voice))
        compose.onNodeWithContentDescription("Pausar e descartar a gravação").performClick()
        compose.onNodeWithText("Live · Microfone pausado").assertIsDisplayed()
        compose.onNodeWithContentDescription("Retomar microfone").performClick()
        compose.onNodeWithText("Live · Ouvindo").assertIsDisplayed()
        compose.runOnIdle { phase.value = Res.string.live_speaking }
        compose.onNodeWithContentDescription("Retomar microfone").assertDoesNotExist()
        compose.onNodeWithContentDescription("Pular fala").performClick()
        compose.onNodeWithText("Live · Aguardando resposta").assertIsDisplayed()
        compose.onNodeWithContentDescription("Parar Live").performClick()
        compose.runOnIdle { assertTrue(stopped) }
    }
}
