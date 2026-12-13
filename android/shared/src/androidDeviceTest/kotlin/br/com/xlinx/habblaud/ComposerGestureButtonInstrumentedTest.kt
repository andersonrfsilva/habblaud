package br.com.xlinx.habblaud

import androidx.compose.material3.TextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import br.com.xlinx.habblaud.data.SessionKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComposerGestureButtonInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val session = SessionKey("http://localhost", "omp", ".omp", "first")
    private val button get() = compose.onNodeWithTag("action")

    @Test fun longAndShortAreIndependentAndNeverBothRun() {
        val canTap = mutableStateOf(true)
        val canHold = mutableStateOf(false)
        val actions = mutableListOf<String>()
        compose.setContent {
            ComposerGestureButton(session, "Send", "Stop",
                onTap = if (canTap.value) { { actions += "send" } } else null,
                onHold = if (canHold.value) { { actions += "stop" } } else null,
                modifier = Modifier.testTag("action"),
            ) {}
        }
        button.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick))
        button.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(emptyList<String>(), actions) }
        button.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(listOf("send"), actions)
            canTap.value = false
            canHold.value = true
        }
        button.assertIsEnabled().assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        button.performTouchInput { click(); longClick() }
        compose.runOnIdle {
            assertEquals(listOf("send", "stop"), actions)
            canTap.value = true
        }
        button.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(listOf("send", "stop", "stop"), actions) }
    }

    @Test fun cancellingOrChangingSessionWhilePressedDoesNotTriggerEitherAction() {
        val selected = mutableStateOf(session)
        val actions = mutableListOf<String>()
        compose.setContent {
            TextField("", {}, leadingIcon = {
                ComposerGestureButton(selected.value, "Attach", "Shake",
                    onTap = { actions += "attach" },
                    onHold = { actions += "shake" },
                    modifier = Modifier.testTag("action"),
                    context = "60%",
                ) {}
            })
        }
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "60%"))
        button.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
        button.performTouchInput { down(center); cancel() }
        button.performTouchInput { down(center) }
        compose.runOnIdle { selected.value = session.copy(sessionId = "second") }
        button.performTouchInput { advanceEventTime(1000); up() }
        compose.runOnIdle { assertEquals(emptyList<String>(), actions) }
        button.performTouchInput { click(); longClick() }
        compose.runOnIdle { assertEquals(listOf("attach", "shake"), actions) }
    }
}
