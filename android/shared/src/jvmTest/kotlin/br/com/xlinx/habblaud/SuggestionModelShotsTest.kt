package br.com.xlinx.habblaud

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(InternalComposeUiApi::class)
class SuggestionModelShotsTest {
    private val qwen = SuggestionModel("Qwen/Qwen3.7-Flash", 0.03, 0.13)
    private val models = listOf(
        SuggestionModel("deepseek/deepseek-v4-flash", 0.14, 0.28), qwen, SuggestionModel("zai-org/GLM-5-Flash", 0.0, 0.0),
    )
    private val settings = CommandCodeSettings(zdr = false, suggestions = true, model = qwen, models = models)

    /** Monta o bloco, abre o seletor se pedido e devolve os textos na tela. */
    private fun shot(name: String, value: CommandCodeSettings, open: Boolean, choose: (SuggestionModel) -> Unit = {}): List<String> {
        val scene = ImageComposeScene(780, if (open) 1400 else 760, Density(2f)) {
            MaterialTheme { Surface { CommandCodeBlock(value, emptySet(), emptyMap(), { _, _ -> }, choose) } }
        }
        var time = 0L
        // O primeiro quadro sai em branco.
        fun settle() = repeat(30) { time += 50_000_000; scene.render(time); Thread.sleep(5) }
        fun nodes(): List<SemanticsNode> {
            fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
            return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
        }
        try {
            settle()
            if (open) {
                val row = nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == "suggestion-model" }
                assertNotNull(row.config[SemanticsActions.OnClick].action).invoke()
                settle()
            }
            if (System.getenv("ZAP_SUGGEST_SHOTS") != null) {
                val png = assertNotNull(scene.render(time + 1_000_000_000).encodeToData(EncodedImageFormat.PNG))
                File("/tmp/zap-suggest").apply { mkdirs() }.resolve("$name.png").writeBytes(png.bytes)
            }
            return nodes().flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        } finally {
            scene.close()
        }
    }

    @Test
    fun rowPickerAndBlockedStates() {
        assertTrue(shot("linha", settings, open = false).any { "limite $0.03 / $0.13" in it })
        val texts = shot("seletor", settings, open = true)
        // Ordem por preço: grátis, Qwen, DeepSeek.
        val prices = listOf("grátis", "$0.03 / $0.13", "$0.14 / $0.28").map(texts::indexOf)
        assertTrue(prices.first() >= 0 && prices == prices.sorted(), "$texts")
        assertTrue("cerca de $0.073 por 1.000 sugestões" in texts, "$texts")
        val dearer = settings.copy(blocked = "price", models = listOf(qwen.copy(input = 0.05)))
        assertTrue(shot("bloqueado", dearer, open = false).any { "agora $0.05 / $0.13, limite $0.03 / $0.13" in it })
        assertTrue(shot("vazio", settings.copy(models = emptyList()), open = true).any { "depois de abrir um Command Code" in it })
    }
}
