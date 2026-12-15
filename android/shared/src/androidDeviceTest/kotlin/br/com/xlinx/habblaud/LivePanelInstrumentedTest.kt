package br.com.xlinx.habblaud

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.core.app.ApplicationProvider
import br.com.xlinx.habblaud.data.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.json.JSONObject
import java.util.concurrent.TimeUnit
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

    @Test fun previewUsesDraftAndCharacterOverrideStaysOnItsServer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        initializeStorage(context)
        val prefs = context.getSharedPreferences("live_voice", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""{"audio":"${"AAAA".repeat(1600)}"}"""))
                server.enqueue(MockResponse().setBody("""{"members":[{"id":"g","name":"Gabriela"}]}"""))
                HabblaudApi(server.url("/").toString().removeSuffix("/")).use { api ->
                    compose.setContent {
                        MaterialTheme {
                            Column(Modifier.verticalScroll(rememberScrollState())) { LiveVoiceSettings(api) }
                        }
                    }
                    fun click(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
                    compose.onNodeWithText("Silêncio antes de enviar: 3 s").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithContentDescription("Silêncio antes de enviar")
                        .performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
                    assertEquals(3, context.liveSilenceSeconds())
                    click("Voz: Dora")
                    compose.onNodeWithText("Faber (Piper)").performClick()
                    compose.onNodeWithContentDescription("Velocidade global")
                        .performSemanticsAction(SemanticsActions.SetProgress) { it(1.25f) }
                    click("Ouvir prévia")
                    compose.waitUntil(5_000) { server.requestCount > 0 }
                    val request = checkNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                    assertEquals("/api/live/speak", request.path)
                    val body = JSONObject(request.body.readUtf8())
                    assertEquals("piper_faber", body.getString("voice"))
                    assertEquals(1.25, body.getDouble("speed"), 0.001)
                    assertEquals("pf_dora" to 1f, context.liveVoice(api.origin, null))
                    compose.waitUntil(5_000) { compose.onAllNodesWithText("Ouvir prévia").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("Não foi possível ouvir a prévia. Tente novamente.").assertDoesNotExist()
                    click("Salvar")
                    assertEquals(4, context.liveSilenceSeconds())
                    click("Configurar: Padrão global")
                    compose.waitUntil(5_000) { compose.onAllNodesWithText("Gabriela").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("Gabriela").performClick()
                    click("Voz: Usar padrão (Faber (Piper))")
                    compose.onNodeWithText("Santa").performClick()
                    click("Salvar")
                    assertEquals("pm_santa" to 1.25f, context.liveVoice(api.origin, "g"))
                    assertEquals("piper_faber" to 1.25f, context.liveVoice("https://outro", "g"))
                    click("Voz: Santa")
                    compose.onNodeWithText("Usar padrão (Faber (Piper))").performClick()
                    click("Salvar")
                    assertEquals("piper_faber" to 1.25f, context.liveVoice(api.origin, "g"))
                }
            }
        } finally {
            prefs.edit().clear().apply()
        }
    }

    @Test fun avatarBadgeAnnouncesActivityAndStopsPulsingWhenPaused() {
        val phase = mutableStateOf(Res.string.live_listening)
        compose.mainClock.autoAdvance = false
        compose.setContent { MaterialTheme { LiveAvatarBadge(phase.value) } }

        compose.mainClock.advanceTimeBy(64)
        val listening = compose.onNodeWithContentDescription("Live · Ouvindo").assertIsDisplayed()
        val first = listening.captureToImage().asAndroidBitmap()
        compose.mainClock.advanceTimeBy(650)
        assertFalse(first.sameAs(listening.captureToImage().asAndroidBitmap()))

        compose.runOnIdle { phase.value = Res.string.live_speaking }
        compose.mainClock.advanceTimeBy(32)
        compose.onNodeWithContentDescription("Live · Falando").assertIsDisplayed()

        compose.runOnIdle { phase.value = Res.string.live_paused }
        compose.mainClock.advanceTimeBy(32)
        val paused = compose.onNodeWithContentDescription("Live · Microfone pausado").assertIsDisplayed()
        val staticBadge = paused.captureToImage().asAndroidBitmap()
        compose.mainClock.advanceTimeBy(650)
        assertTrue(staticBadge.sameAs(paused.captureToImage().asAndroidBitmap()))
    }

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
        compose.runOnIdle { wave.partial = "Ainda estou pensando" }
        compose.onNodeWithText("Ainda estou pensando").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pausar e descartar a gravação").performClick()
        compose.onNodeWithText("Live · Microfone pausado").assertIsDisplayed()
        compose.onNodeWithText("Ainda estou pensando").assertDoesNotExist()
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
