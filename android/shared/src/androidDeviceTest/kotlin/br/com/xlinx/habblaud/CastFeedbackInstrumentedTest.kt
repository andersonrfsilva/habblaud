package br.com.xlinx.habblaud

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

class CastFeedbackInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun progressEndsWhenServerRespondsOrConfirmationIsLost() {
        val status = mutableStateOf("pending")
        val dark = mutableStateOf(false)
        compose.setContent {
            MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                CastFeedback(status.value, if (status.value == "failed") "Pasta indisponível" else null)
            }
        }
        val progress = compose.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark.value = night; status.value = "pending" }
            compose.onNodeWithText("Pedido enviado", substring = true).assertIsDisplayed()
            progress.assertIsDisplayed()
            compose.onNodeWithContentDescription("Fechar").performClick()
            progress.assertDoesNotExist()
            for ((state, text) in listOf("done" to "Pedido concluído", "failed" to "Pasta indisponível", "unknown" to "Não foi possível confirmar")) {
                compose.runOnIdle { status.value = state }
                progress.assertDoesNotExist()
                val notice = compose.onNodeWithText(text, substring = true)
                notice.assertIsDisplayed()
                if (state == "done") {
                    compose.mainClock.autoAdvance = false
                    try {
                        compose.mainClock.advanceTimeBy(1_400)
                        notice.assertIsDisplayed()
                        compose.mainClock.advanceTimeBy(200)
                        notice.assertDoesNotExist()
                    } finally {
                        compose.mainClock.autoAdvance = true
                    }
                } else {
                    compose.mainClock.advanceTimeBy(3_100)
                    notice.assertIsDisplayed()
                }
            }
        }
    }
}
