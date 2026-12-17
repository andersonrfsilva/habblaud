package br.com.xlinx.habblaud

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PredictionChoicesInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun expandedChoicesWrapAndSelectTheFullDraft() {
        val choices = listOf("Revisar", "Executar os testes", "Mostrar o resultado", "Verifique ${"cada alteração e ".repeat(25)}resuma.")
        var draft = ""
        compose.setContent { MaterialTheme { PredictionChoices(choices, onAccept = { draft = it }) } }
        compose.onNodeWithText("Sugestões").performClick()
        val rows = choices.map { compose.onNodeWithText(it).getUnclippedBoundsInRoot() }
        assertTrue(rows.zipWithNext().all { (a, b) -> a.bottom <= b.top })
        assertTrue(rows.last().bottom - rows.last().top > rows.first().bottom - rows.first().top)
        compose.onNodeWithText(choices.last()).performScrollTo().performClick()
        compose.onNodeWithText(choices.last()).assertDoesNotExist()
        assertEquals(choices.last(), draft)
    }
}
