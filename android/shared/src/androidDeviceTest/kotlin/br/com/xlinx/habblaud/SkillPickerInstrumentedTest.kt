package br.com.xlinx.habblaud

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.TextField
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.*
import androidx.compose.ui.input.key.*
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
                        var draft by remember { mutableStateOf("") }
                        var open by remember { mutableStateOf(false) }
                        Column {
                            val command = skillCommand(draft, draft.length)
                            val handle = if (open && command != null) SkillPicker(
                                api, item, item.agentId!!, store, command.query, Modifier,
                                canInsert = { decodeSkillDraft(draft).fits(command, it) },
                                onUnauthorized = { error("unexpected unauthorized response") },
                                onDismiss = { open = false },
                                onChoose = { draft = requireNotNull(decodeSkillDraft(draft).choose(command, it)).encode(); open = false },
                                onFavorite = { _, _ -> },
                            ) else null
                            TextField(draft, { draft = it; open = true }, Modifier.testTag("input").onPreviewKeyEvent {
                                it.type == KeyEventType.KeyDown && handle?.invoke(it.key) == true
                            })
                        }
                    }
                }
                val input = compose.onNodeWithTag("input")
                input.performClick().performTextInput("pedido /")
                fun awaitSkill() = compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("skill:equipe/revisão").fetchSemanticsNodes().size == 1
                }
                awaitSkill()
                input.assertIsFocused().performKeyInput { pressKey(Key.Escape) }
                input.assertTextContains("pedido /").performTextInput("TEXTUAL")
                awaitSkill()
                input.performKeyInput { pressKey(Key.Enter) }
                input.assertTextContains("Use skill://equipe/revisão\npedido ")
                compose.onNodeWithTag("skill-suggestions").assertDoesNotExist()
                assertEquals(2, server.requestCount)
                val request = server.takeRequest().requestUrl!!
                assertEquals("agent:a+b", request.queryParameter("agent"))
                assertEquals("session/1", request.queryParameter("expectedSessionId"))
            }
        }
    }
}
