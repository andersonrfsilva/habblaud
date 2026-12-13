package br.com.xlinx.habblaud

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import br.com.xlinx.habblaud.data.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SkillPickerInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @OptIn(ExperimentalTestApi::class)
    @Test fun cancelAndKeyboardSelectionKeepDraftUntilReferenceIsChosen() {
        initializeStorage(ApplicationProvider.getApplicationContext<Context>())
        val store = LocalStateStore()
        MockWebServer().use { server ->
            val response = """{"sessionId":"session/1","skills":[{"name":"equipe/revisão","description":"Revisão textual"}]}"""
            repeat(2) { server.enqueue(MockResponse().setBody(response)) }
            HabblaudApi(server.url("/").toString().removeSuffix("/")).use { api ->
                val key = SessionKey(api.origin, "omp", "account", "session/1")
                val item = SessionItem(key, "agent:a+b", "Fixture", null, null, null)
                compose.setContent {
                    MaterialTheme {
                        var open by remember { mutableStateOf(false) }
                        var draft by remember { mutableStateOf("/pedido") }
                        TextButton(onClick = { open = true }) { Text(draft) }
                        if (open) SkillPicker(
                            api, item, item.agentId!!, store,
                            canInsert = { canInsertSkill(draft, it, true) },
                            onUnauthorized = { error("unexpected unauthorized response") },
                            onDismiss = { open = false },
                            onChoose = { draft = requireNotNull(skillDraft(draft, it, true)); open = false },
                            onFavorite = { _, _ -> },
                        )
                    }
                }
                fun open() {
                    compose.onNodeWithText("/pedido").performClick()
                    compose.waitUntil(5_000) { compose.onAllNodesWithText("equipe/revisão").fetchSemanticsNodes().size == 1 }
                }
                open()
                compose.onNodeWithText("Cancelar").performClick()
                compose.onNodeWithText("/pedido").assertExists()
                open()
                compose.onNodeWithText("Buscar skills").performTextInput("TEXTUAL")
                compose.onNodeWithText("Buscar skills").performKeyInput { pressKey(Key.Enter) }
                compose.onNodeWithText("Use skill://equipe/revisão\npedido").assertExists()
                compose.onNodeWithText("Buscar skills").assertDoesNotExist()
                assertEquals(2, server.requestCount)
                val request = server.takeRequest().requestUrl!!
                assertEquals("agent:a+b", request.queryParameter("agent"))
                assertEquals("session/1", request.queryParameter("expectedSessionId"))
            }
        }
    }
}
