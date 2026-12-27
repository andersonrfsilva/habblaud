package br.com.xlinx.habblaud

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
import br.com.xlinx.habblaud.data.conversationMatches
import br.com.xlinx.habblaud.data.findMarkdownBlocks
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class MarkdownDirectiveBlockTest {
    private val text = """
        Pronto.
        :::warning Teste antes de **orientar**
        - um
        - dois
        :::
        :::note
        Sem título.
        :::
        :::details Os 91 nomes
        escondido aqui
        :::
        ::::columns
        :::column Antes
        1
        :::
        :::column Depois
        2
        :::
        ::::
        Fim.
    """.trimIndent()

    /** Desenha a resposta, abre o bloco recolhido se pedido e devolve os textos na tela. */
    private fun texts(name: String, dark: Boolean = false, find: FindRowRender? = null, open: Boolean = false): List<String> {
        val api = HabblaudApi("http://127.0.0.1:1")
        val scene = ImageComposeScene(840, 1600, Density(2f)) {
            MaterialTheme(if (dark) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    EntryView(TerminalEntry("a", "assistant", text), emptyMap(), expanded = true, onExpanded = {}, api = api, find = find)
                }
            }
        }
        var time = 0L
        fun nodes(): List<SemanticsNode> {
            fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
            return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
        }
        fun shown() = nodes().flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        // O Markdown é analisado fora da thread da tela.
        fun settle(done: () -> Boolean) {
            repeat(200) { time += 50_000_000; scene.render(time); if (done()) return; Thread.sleep(10) }
        }
        try {
            settle { "Fim." in shown() }
            if (open) {
                val header = nodes().first { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Expandir" }
                assertNotNull(header.config[SemanticsActions.OnClick].action).invoke()
                settle { "escondido aqui" in shown() }
            }
            System.getenv("ZAP_DIRECTIVE_SHOTS")?.let { dir ->
                val png = assertNotNull(scene.render(time + 1).encodeToData(EncodedImageFormat.PNG))
                File(dir).apply { mkdirs() }.resolve("$name.png").writeBytes(png.bytes)
            }
            return shown()
        } finally {
            scene.close()
        }
    }

    @Test fun avisosAparecemSemAMarcaEDetalhesAbremNoToque() {
        val closed = texts("claro")
        assertTrue(closed.none { ":::" in it }, "$closed")
        assertTrue(closed.containsAll(listOf("Teste antes de orientar", "Nota", "Sem título.", "Os 91 nomes", "Antes", "Depois", "Fim.")), "$closed")
        assertFalse("escondido aqui" in closed)
        assertTrue("escondido aqui" in texts("escuro", dark = true, open = true))
    }

    @Test fun buscaAbreOBlocoRecolhidoComResultado() {
        val hit = conversationMatches(listOf(findMarkdownBlocks(chatMarkdown(text))), "escondido").single().location
        assertTrue("escondido aqui" in texts("busca", find = FindRowRender("escondido", setOf(hit.block), hit, null)))
    }
}
