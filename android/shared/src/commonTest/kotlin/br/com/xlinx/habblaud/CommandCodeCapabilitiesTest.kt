package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class CommandCodeCapabilitiesTest {
    @Test fun commandCodeGetsDeliveryModesControlsAndContextButNoOmpTools() {
        assertEquals(listOf("followUp", "steer"), deliveryModes("commandcode"))
        assertEquals("followUp", messageDelivery("commandcode", "aside"))
        assertEquals("steer", messageDelivery("commandcode", "steer"))
        assertTrue(supportsSessionControl("commandcode"))
        assertFalse(supportsNewSession("commandcode"))
        assertEquals(setOf("model", "thinking", "compact"), controlKinds("commandcode"))
        assertEquals(setOf("model", "thinking", "shake"), controlKinds("omp"))
        assertEquals(listOf("off", "low", "medium", "high", "xhigh", "max"), thinkingLevels("commandcode"))
        assertEquals(THINKING_LEVELS, thinkingLevels("omp"))
        assertFalse(ompTools("commandcode"))
    }

    @Test fun commandCodeSnapshotContextIsShown() {
        val agent = wireJson.parseToJsonElement("""{"id":"agent","kind":"main","provider":"commandcode","account":"a","sessionId":"cc","status":"idle","context":{"tokens":40000,"window":200000}}""").jsonObject
        val item = assertNotNull(parseSessionItem(agent, "https://example.test", null, serverTime = 0))
        assertTrue(reliableContext(item.key.provider, item.contextTokens, item.contextWindow))
    }

    @Test fun stopNowChangesTheLabelAndAsideIsOnlyForTheMainAgent() {
        fun item(extra: String) = assertNotNull(parseSessionItem(wireJson.parseToJsonElement(
            """{"id":"agent","kind":"main","provider":"commandcode","account":"a","sessionId":"cc","status":"working"$extra}""").jsonObject,
            "https://example.test", null, serverTime = 0))
        val old = item(""","canMessage":true""")
        val now = item(""","canMessage":true,"stopNow":true""")
        assertEquals(Res.string.stop_after_step, stopLabel(old.key.provider, old.stopNow))
        assertEquals(Res.string.stop_agent, stopLabel(now.key.provider, now.stopNow))
        assertEquals(Res.string.stop_agent, stopLabel("omp", false))
        assertTrue(asideAvailable(old))
        assertFalse(asideAvailable(old.copy(sub = true)))
        assertFalse(asideAvailable(item("")))
        assertFalse(asideAvailable(old.copy(agentId = null)))
        assertEquals(listOf("followUp", "steer"), deliveryModes("commandcode"))
    }
}
