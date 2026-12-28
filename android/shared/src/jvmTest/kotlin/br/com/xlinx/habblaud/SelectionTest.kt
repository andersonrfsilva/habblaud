package br.com.xlinx.habblaud

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.scene.ComposeScenePointer
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.TerminalEntry
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class SelectionTest {
    /** Nunca toca na área de transferência do sistema. */
    private class FakeClipboard : Clipboard {
        var entry: ClipEntry? = null
        override val nativeClipboard = java.awt.datatransfer.Clipboard("teste")
        override suspend fun getClipEntry() = entry
        override suspend fun setClipEntry(clipEntry: ClipEntry?) { entry = clipEntry }
        val text get() = (entry?.nativeClipEntry as? Transferable)?.getTransferData(DataFlavor.stringFlavor) as String?
    }

    private class Screen(val scene: ImageComposeScene, val clipboard: FakeClipboard) {
        private var time = 0L
        fun settle() = repeat(20) { time += 50_000_000; scene.render(time); Thread.sleep(5) }
        fun bounds(text: String): Rect {
            fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
            return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
                .first { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { text in it.text } == true }.boundsInRoot
        }
        private fun send(type: PointerEventType, at: Offset, pointer: PointerType, pressed: Boolean) {
            time += 50_000_000
            val mouse = pointer == PointerType.Mouse
            scene.sendPointerEvent(
                type, listOf(ComposeScenePointer(PointerId(1), at, pressed, pointer)),
                buttons = PointerButtons(isPrimaryPressed = mouse && pressed), timeMillis = time / 1_000_000,
                button = if (mouse && type != PointerEventType.Move) PointerButton.Primary else null,
            )
            scene.render(time)
        }
        fun gesture(path: List<Offset>, pointer: PointerType = PointerType.Mouse) {
            if (pointer == PointerType.Mouse) send(PointerEventType.Move, path.first(), pointer, false)
            send(PointerEventType.Press, path.first(), pointer, true)
            path.drop(1).forEach { send(PointerEventType.Move, it, pointer, true) }
            send(PointerEventType.Release, path.last(), pointer, false)
            settle()
        }
        fun copy(): String? {
            for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) scene.sendKeyEvent(KeyEvent(Key.C, type, isCtrlPressed = !mac, isMetaPressed = mac))
            settle()
            return clipboard.text
        }
        private val mac = System.getProperty("os.name").startsWith("Mac")
    }

    private fun screen(content: @Composable () -> Unit, check: Screen.() -> Unit) {
        val clipboard = FakeClipboard()
        val scene = ImageComposeScene(840, 900, Density(2f)) {
            CompositionLocalProvider(LocalClipboard provides clipboard) { MaterialTheme { content() } }
        }
        try { Screen(scene, clipboard).apply { settle(); check() } } finally { scene.close() }
    }

    private fun collapsedReply(check: Screen.(expansions: () -> Int) -> Unit) {
        val api = HabblaudApi("http://127.0.0.1:1")
        val reply = "Primeira frase da resposta recolhida. " + "Detalhe da resposta longa que fica escondido até abrir. ".repeat(60)
        var expansions = 0
        try {
            screen({
                EntryView(TerminalEntry("a", "assistant", reply), emptyMap(), expanded = false, onExpanded = { assertTrue(it); expansions++ }, api = api)
            }) { check { expansions } }
        } finally { api.close() }
    }

    @Test fun clickOnTheCollapsedReplyExpandsOnce() = collapsedReply { expansions ->
        gesture(listOf(bounds("Primeira frase").center))
        assertEquals(1, expansions())
    }

    @Test fun tapOnTheCollapsedReplyExpandsOnce() = collapsedReply { expansions ->
        gesture(listOf(bounds("Primeira frase").center), pointer = PointerType.Touch)
        assertEquals(1, expansions())
    }

    @Test fun dragOnTheCollapsedReplySelectsWithoutExpanding() = collapsedReply { expansions ->
        val text = bounds("Primeira frase")
        val start = text.topLeft + Offset(2f, 10f)
        gesture(listOf(start, start + Offset(60f, 0f), start + Offset(200f, 0f)))
        assertEquals(0, expansions())
        val copied = assertNotNull(copy())
        assertTrue(copied.isNotEmpty() && copied in "Primeira frase da resposta recolhida.", copied)
    }

    @Test fun selectionAcrossACodeBlockSkipsTheCopyButton() = screen({
        SelectionContainer {
            Column {
                Text("antes do bloco")
                CopyableCode("val x = 1") { Text("val x = 1") }
                Text("depois do bloco")
            }
        }
    }) {
        assertNotNull(bounds("Copiar"))
        val from = bounds("antes do bloco")
        val to = bounds("depois do bloco")
        gesture(listOf(from.topLeft + Offset(1f, 10f), from.center, to.center, to.bottomRight - Offset(1f, 10f)))
        val copied = assertNotNull(copy())
        for (part in listOf("antes do bloco", "val x = 1", "depois do bloc")) assertTrue(part in copied, copied)
        assertFalse("Copiar" in copied, copied)
    }
}
