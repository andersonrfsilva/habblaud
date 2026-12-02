package br.com.xlinx.habblaud

import kotlin.test.Test
import kotlin.test.assertEquals

class CastActionsTest {
    @Test fun newCommandCodeCastSendsOnlyRuntime() {
        assertEquals("""{"runtime":"commandcode"}""", newCommandCodeCastBody().toString())
    }
}
