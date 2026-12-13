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
    @Test fun commandArgumentsUseExactDraftAndChainWithoutSending() {
        initializeStorage(ApplicationProvider.getApplicationContext<Context>())
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"sessionId":"s","items":[{"label":"test","description":"Testar servidor","text":"/mcp test  "}]}"""))
            server.enqueue(MockResponse().setBody("""{"sessionId":"s","items":[{"label":"alpha","text":"/mcp test  alpha "}]}"""))
            server.enqueue(MockResponse().setBody("""{"sessionId":"s","items":[],"hint":"<opção>"}"""))
            HabblaudApi(server.url("/").toString().removeSuffix("/")).use { api ->
                val session = SessionKey(api.origin, "omp", "account", "s")
                compose.setContent {
                    MaterialTheme {
                        var draft by remember { mutableStateOf("") }
                        var open by remember { mutableStateOf(false) }
                        Column {
                            val handle = if (open) CompletionPicker(api, session, "agent:a+b", draft, Modifier,
                                onDismiss = { open = false }, onChoose = { draft = it }) else null
                            TextField(draft, { draft = it; open = true }, Modifier.testTag("input").onPreviewKeyEvent {
                                it.type == KeyEventType.KeyDown && handle?.invoke(it.key) == true
                            })
                        }
                    }
                }
                fun awaitText(text: String) = compose.waitUntil(5_000) {
                    compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1
                }
                val input = compose.onNodeWithTag("input")
                input.performClick().performTextInput("/mcp ")
                awaitText("Testar servidor")
                compose.onNodeWithText("test").performClick()
                awaitText("alpha")
                input.assertTextContains("/mcp test  ").performKeyInput { pressKey(Key.Enter) }
                awaitText("<opção>")
                input.assertTextContains("/mcp test  alpha ")
                compose.onNodeWithTag("skill-suggestions").assertDoesNotExist()
                assertEquals(3, server.requestCount)
                for (line in listOf("/mcp ", "/mcp test  ", "/mcp test  alpha ")) {
                    val request = server.takeRequest()
                    assertEquals("POST", request.method)
                    assertEquals("/api/messages/completions", request.path)
                    assertEquals(wireJson.parseToJsonElement("""{"agentId":"agent:a+b","expectedSessionId":"s","slash":"$line"}"""),
                        wireJson.parseToJsonElement(request.body.readUtf8()))
                }
            }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun cancelAndKeyboardSelectionKeepDraftUntilReferenceIsChosen() {
        initializeStorage(ApplicationProvider.getApplicationContext<Context>())
        val store = LocalStateStore()
        MockWebServer().use { server ->
            val response = """{"sessionId":"session/1","skills":[{"name":"equipe/revisão","description":"Revisão textual"}],"commands":[{"name":"textual"}]}"""
            repeat(3) { server.enqueue(MockResponse().setBody(response)) }
            HabblaudApi(server.url("/").toString().removeSuffix("/")).use { api ->
                val key = SessionKey(api.origin, "omp", "account", "session/1")
                val item = SessionItem(key, "agent:a+b", "Fixture", null, null, null)
                compose.setContent {
                    MaterialTheme {
                        var draft by remember { mutableStateOf("") }
                        var open by remember { mutableStateOf(false) }
                        Column {
                            val command = skillCommand(draft, draft.length)
                            val loaded = if (open && command != null) rememberSkillCatalog(api, item, item.agentId!!, store) {
                                error("unexpected unauthorized response")
                            } else null
                            val handle = if (loaded != null && command != null) SkillPicker(
                                loaded.first, loaded.second, command, Modifier,
                                canInsert = { decodeSkillDraft(draft).fits(command, it.name) },
                                onDismiss = { open = false },
                                onChoose = {
                                    val current = decodeSkillDraft(draft)
                                    draft = requireNotNull(if (it.command) current.insertCommand(command, it.name)
                                        else current.choose(command, it.name)).encode()
                                    open = false
                                },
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
                compose.onNodeWithTag("command:textual").assertDoesNotExist()
                input.performKeyInput { pressKey(Key.Enter) }
                input.assertTextContains("Use skill://equipe/revisão\npedido ")
                compose.onNodeWithTag("skill-suggestions").assertDoesNotExist()
                input.performTextReplacement("/tex")
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("command:textual").fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithTag("skill-star:textual").assertDoesNotExist()
                compose.onNodeWithTag("command:textual").performClick()
                input.assertTextContains("/textual ")
                compose.onNodeWithTag("skill-suggestions").assertDoesNotExist()
                assertEquals(3, server.requestCount)
                val request = server.takeRequest().requestUrl!!
                assertEquals("agent:a+b", request.queryParameter("agent"))
                assertEquals("session/1", request.queryParameter("expectedSessionId"))
            }
        }
    }
}
