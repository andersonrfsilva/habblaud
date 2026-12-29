package br.com.xlinx.habblaud

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import br.com.xlinx.habblaud.data.AsideController
import br.com.xlinx.habblaud.data.HabblaudApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(InternalComposeUiApi::class)
class AsideEnterTest {
    @Test
    fun enterSendsOnceAndShiftEnterDoesNot() {
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val api = HabblaudApi("http://127.0.0.1:1")
        val sent = mutableListOf<String>()
        val topic = """{"id":"t","createdAt":1,"turns":[{"id":"q","question":"oi","answer":"","status":"running"}]}"""
        val controller = AsideController({ _, body ->
            if (body == null) """{"topics":[${if (sent.isEmpty()) "" else topic}]}"""
            else {
                sent += body
                """{"topic":$topic}"""
            }
        }, scope, {})
        controller.open("agent")
        val scene = ImageComposeScene(780, 900, Density(1f)) {
            MaterialTheme { AsidePane(controller, api, false, Modifier) {} }
        }
        var time = 0L
        fun settle() = repeat(20) { time += 50_000_000; scene.render(time); Thread.sleep(5) }
        fun input(): SemanticsNode {
            fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
            return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
                .first { it.config.getOrNull(SemanticsProperties.TestTag) == "aside-input" }
        }
        fun type(text: String) { input().config[SemanticsActions.SetText].action!!(AnnotatedString(text)); settle() }
        fun text() = input().config[SemanticsProperties.EditableText].text
        fun press(shift: Boolean = false) {
            scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown, isShiftPressed = shift))
            scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyUp, isShiftPressed = shift))
            settle()
        }
        try {
            settle()
            press()
            assertEquals(0, sent.size, "campo vazio não envia")
            type("oi")
            press(shift = true)
            assertEquals(0, sent.size, "Shift+Enter não envia")
            type("oi")
            press()
            assertEquals(1, sent.size)
            assertEquals("", text())
            type("outra")
            press()
            assertEquals(1, sent.size, "resposta em andamento não envia")
            assertEquals("outra", text())
        } finally {
            scene.close()
            controller.close()
            scope.cancel()
            api.close()
        }
    }
}
