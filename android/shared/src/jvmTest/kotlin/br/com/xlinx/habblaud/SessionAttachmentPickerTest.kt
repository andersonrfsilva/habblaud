package br.com.xlinx.habblaud

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.ImageComposeScene
import br.com.xlinx.habblaud.data.SessionKey
import kotlin.test.Test
import kotlin.test.assertEquals

class SessionAttachmentPickerTest {
    private val key = SessionKey("o", "omp", "a", "1")

    @Test
    fun arquivoEscolhidoSobreviveARecriacaoEEsperaAConversa() {
        val selected = mutableListOf<List<String>>()
        var deliver: (List<String>) -> Unit = {}
        var pick: (SessionKey) -> Unit = {}
        var frame = 0L
        fun screen(registry: SaveableStateRegistry, current: SessionKey?) = ImageComposeScene(10, 10).apply {
            setContent {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    pick = rememberSessionAttachmentPicker(current, { selected += it.toList() }) { result -> deliver = result; {} }.pick
                }
            }
            repeat(3) { render(frame++) }
        }

        val first = SaveableStateRegistry(null) { true }
        val before = screen(first, key)
        pick(key)
        val saved = first.performSave()
        before.close()

        // Recriada: o resultado chega com a conversa ainda não reaberta.
        val second = SaveableStateRegistry(saved) { true }
        val restoring = screen(second, null)
        deliver(listOf("content://foto"))
        repeat(3) { restoring.render(frame++) }
        assertEquals(emptyList<List<String>>(), selected)
        val pending = second.performSave()
        restoring.close()

        screen(SaveableStateRegistry(pending) { true }, key).close()
        assertEquals(listOf(listOf("content://foto")), selected)
    }
}
