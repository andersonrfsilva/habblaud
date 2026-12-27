package br.com.xlinx.habblaud

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.TerminalEntry
import br.com.xlinx.habblaud.data.encodeConversation
import br.com.xlinx.habblaud.data.wireJson
import kotlinx.serialization.json.jsonObject
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class ToolGroupTest {
    private val long = (1..40).joinToString("\n") { "linha $it" }
    private val entries = listOf(
        TerminalEntry("k1", "thinking", "**Plano**\n\n- ler\n- testar"),
        TerminalEntry("k2", "thinking", "Rodo `npm test` agora."),
        TerminalEntry("t1", "tool", "", title = "Read(scripts/release.sh)"),
        TerminalEntry("t1:r", "result", long, toolUseId = "t1", truncated = true),
        TerminalEntry("t2", "tool", "npm test", title = "Bash(npm test)"),
        TerminalEntry("t2:r", "result", "1 failed, 41 passed", toolUseId = "t2", error = true),
        TerminalEntry("t3", "tool", "./gradlew assembleRelease", title = "Bash(" + "./gradlew assembleRelease ".repeat(6) + ")"),
    )

    private class Screen(val scene: ImageComposeScene) {
        private var time = 0L
        private fun nodes(): List<SemanticsNode> {
            fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
            return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
        }
        private fun SemanticsNode.words(): List<String> =
            config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + children.flatMap { it.words() }
        fun words() = nodes().flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        fun settle() = repeat(40) { time += 50_000_000; scene.render(time); Thread.sleep(5) }
        fun tap(text: String) {
            val node = nodes().last { it.config.getOrNull(SemanticsActions.OnClick) != null && text in it.words() }
            assertNotNull(node.config[SemanticsActions.OnClick].action).invoke()
            settle()
        }
        fun save(name: String) = System.getenv("ZAP_DIRECTIVE_SHOTS")?.let { dir ->
            val png = assertNotNull(scene.render(time + 1).encodeToData(EncodedImageFormat.PNG))
            File(dir).apply { mkdirs() }.resolve("$name.png").writeBytes(png.bytes)
        }
    }

    private fun screen(expanded: Boolean, dark: Boolean = false, check: Screen.() -> Unit) {
        val api = HabblaudApi("http://127.0.0.1:1")
        val results = entries.filter { it.kind == "result" }.groupBy { it.toolUseId }
        val scene = ImageComposeScene(840, 1900, Density(2f)) {
            MaterialTheme(if (dark) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Column { groupTurn(entries).forEach { EntryView(it.entry, results, it.count, it.tools, expanded = expanded, onExpanded = {}, api = api) } }
                }
            }
        }
        try { Screen(scene).apply { settle(); check() } } finally { scene.close() }
    }

    @Test fun grupoFechadoContaAsFalhas() = screen(expanded = false) {
        assertTrue("1 falhou" in words(), "${words()}")
        assertFalse("Bash(npm test)" in words())
    }

    @Test fun ferramentaAbreNoToqueEMostraOEstado() = screen(expanded = true) {
        assertTrue(words().containsAll(listOf("Concluída", "Falhou", "Sem resultado", "Bash(npm test)")), "${words()}")
        assertFalse("1 failed, 41 passed" in words())
        tap("Bash(npm test)")
        assertTrue(words().containsAll(listOf("Entrada", "Resultado", "npm test", "1 failed, 41 passed")))
        assertFalse("Ver tudo" in words())
        tap("Read(scripts/release.sh)")
        save("ferramentas-claro")
        tap("Ver tudo")
        assertTrue("Ver menos" in words())
        tap("Ver menos")
        assertTrue("Ver tudo" in words())
    }

    @Test fun pensamentoSaiFormatado() = screen(expanded = true, dark = true) {
        tap("Bash(npm test)")
        save("ferramentas-escuro")
        assertTrue("Plano" in words(), "${words()}")
        assertTrue(words().none { "**" in it || "---" in it })
    }

    @Test fun falhaVemDoServidorEFicaNoCache() {
        val parsed = assertNotNull(TerminalEntry.parse(wireJson.parseToJsonElement("""{"kind":"result","id":"r","at":1,"toolUseId":"t","text":"x","error":true}""").jsonObject))
        assertTrue(parsed.error)
        assertEquals(true, "\"error\":true" in encodeConversation(listOf(parsed), false, emptyMap()).toString())
    }
}
