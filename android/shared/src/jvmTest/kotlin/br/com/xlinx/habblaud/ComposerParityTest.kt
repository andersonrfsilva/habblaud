package br.com.xlinx.habblaud

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import br.com.xlinx.habblaud.data.ComposerState
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.MessageDraft
import br.com.xlinx.habblaud.data.ReadingController
import br.com.xlinx.habblaud.data.ReadingState
import br.com.xlinx.habblaud.data.SessionItem
import br.com.xlinx.habblaud.data.parseSessionItem
import br.com.xlinx.habblaud.data.wireJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.jsonObject
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class ComposerParityTest {
    private val states = listOf(
        Triple("ocioso-vazio", "idle", ""),
        Triple("ocioso-com-texto", "idle", "oi"),
        Triple("trabalhando", "working", ""),
    )

    private fun item(provider: String, status: String): SessionItem = assertNotNull(parseSessionItem(
        wireJson.parseToJsonElement(
            """{"id":"agent","kind":"main","provider":"$provider","account":"a","sessionId":"s","status":"$status","canMessage":true,"skillsAvailable":true,"stopNow":true,"asideDelivery":true}""",
        ).jsonObject, "https://host.invalid", null, 0,
    )).copy(contextTokens = 120_000, contextWindow = 200_000)

    /** Sem [text], o rascunho é o do controlador, que muda com a edição. */
    private fun composer(provider: String, status: String, text: String?, check: (ImageComposeScene, () -> Unit) -> Unit) {
        val selected = item(provider, status)
        val state = ReadingState(
            sessions = listOf(selected), selected = selected, connection = "connected",
            messagesAllowed = true, messageGuard = true, accessReady = true,
        )
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val api = HabblaudApi(selected.key.origin)
        val store = LocalStateStore()
        val controller = ReadingController(api, store, scope) {}
        controller.messages.open(selected.key)
        val scene = ImageComposeScene(780, 900, Density(2f)) {
            val live by controller.messages.state.collectAsState()
            MaterialTheme {
                Surface {
                    MessageComposer(
                        selected, state, text?.let { ComposerState(selected.key, MessageDraft(it)) } ?: live, controller, api, store, scope,
                        loginRequired = false, conversationVisible = true, findOpen = false, pickerOpen = false,
                        onAttach = {}, onUnauthorized = {}, onStickToEnd = {},
                    )
                }
            }
        }
        var time = 0L
        // O primeiro quadro sai em branco.
        fun settle() = repeat(20) { time += 50_000_000; scene.render(time); Thread.sleep(5) }
        try {
            settle()
            check(scene, ::settle)
        } finally {
            scene.close()
            scope.cancel()
            api.close()
        }
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> {
        fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
        return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
    }

    /** Papéis, rótulos, ações, posições e tamanhos, sem identidades de objeto. */
    private fun tree(scene: ImageComposeScene): List<String> = nodes(scene).map { node ->
        val config = node.config.map { (key, value) ->
            val shown = if (value is AccessibilityAction<*>) value.label.orEmpty() else value.toString()
            "${key.name}=${shown.replace(Regex("@[0-9a-f]+"), "")}"
        }.sorted()
        "${node.boundsInRoot} ${node.size} $config"
            .replace("Shake (liberar contexto)", "<liberar>").replace("Compactar conversa (/compact)", "<liberar>")
    }

    private fun texts(scene: ImageComposeScene) = nodes(scene).flatMap { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    }

    @Test
    fun commandCodeHasTheSameBoxAsOmp() {
        val shots = System.getenv("ZAP_COMPOSER_SHOTS")?.let { File("/tmp/zap-composer").apply { mkdirs() } }
        for ((name, status, text) in states) {
            val trees = listOf("omp", "commandcode").map { provider ->
                var result = emptyList<String>()
                composer(provider, status, text) { scene, _ ->
                    result = tree(scene)
                    shots?.let {
                        val png = assertNotNull(scene.render(2_000_000_000).encodeToData(EncodedImageFormat.PNG))
                        File(it, "$provider-$name.png").writeBytes(png.bytes)
                    }
                }
                result
            }
            assertTrue(trees[0].any { "<liberar>" in it }, "$name: ${trees[0]}")
            assertEquals(trees[0], trees[1], name)
        }
    }

    @Test
    fun textOverTheLimitWarnsAndKeepsTheDraft() {
        val warning = "O texto passaria de 20000 caracteres e não foi inserido."
        composer("omp", "idle", null) { scene, settle ->
            fun input() = nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == "message-input" }
            fun set(text: String): String {
                assertNotNull(input().config[SemanticsActions.SetText].action).invoke(AnnotatedString(text))
                settle()
                return input().config[SemanticsProperties.EditableText].text
            }
            assertEquals("oi", set("oi"))
            assertEquals("oi", set("a".repeat(20_001)))
            assertTrue(warning in texts(scene), "${texts(scene)}")
            assertEquals("oi!", set("oi!"))
            assertFalse(warning in texts(scene))
            assertEquals(20_000, set("a".repeat(20_000)).length)
            assertFalse(warning in texts(scene))
            set("")
        }
    }

    @Test
    fun holdingTheClipShakesOnOmpAndCompactsOnCommandCode() {
        val wait = "Espere o turno terminar para compactar."
        for (provider in listOf("omp", "commandcode")) for (status in listOf("idle", "working")) {
            composer(provider, status, "") { scene, settle ->
                val clip = nodes(scene).single { it.config.getOrNull(SemanticsProperties.TestTag) == "composer-attach" }
                assertNotNull(clip.config[SemanticsActions.OnLongClick].action).invoke()
                settle()
                val shown = texts(scene)
                val compacts = provider == "commandcode"
                val label = if (compacts) "Compactar" else "Confirmar"
                assertTrue("Contexto" in shown.joinToString(), "$shown")
                assertEquals(compacts && status == "working", wait in shown, "$provider $status $shown")
                val button = nodes(scene).single { node ->
                    node.config.getOrNull(SemanticsActions.OnClick) != null &&
                        node.children.any { child -> child.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }
                }
                assertEquals(compacts && status == "working", button.config.contains(SemanticsProperties.Disabled), "$provider $status")
            }
        }
    }
}
