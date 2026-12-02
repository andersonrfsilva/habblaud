package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.apiError
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class CommandCodeZdrTest {
    private class Server(vararg val replies: () -> String) {
        val calls = mutableListOf<Pair<String, String?>>()
        val request: ApiRequest = { path, body -> calls += path to body?.toString(); replies[calls.size - 1]() }
    }

    @Test fun readsTheServerValueAndHidesWhenUnavailable() = runTest {
        val server = Server(
            { """{"zdr":true}""" },
            { throw apiError(404, null, """{"error":"desligado"}""") },
            { throw apiError(403, null, """{"error":"o elenco só pode ser editado pelo próprio computador"}""") },
            { throw apiError(401, null, "") },
        )
        assertEquals(true, loadCommandCodeZdr(server.request))
        assertNull(loadCommandCodeZdr(server.request))
        assertNull(loadCommandCodeZdr(server.request))
        assertEquals(401, assertFailsWith<ApiException> { loadCommandCodeZdr(server.request) }.status)
        assertEquals<List<Pair<String, String?>>>(List(4) { COMMANDCODE_ZDR_PATH to null }, server.calls)
    }

    @Test fun postsTheChosenValueAndSurfacesTheServerError() = runTest {
        val server = Server({ """{"zdr":true}""" }, { throw apiError(400, null, """{"error":"esperado {zdr: boolean}"}""") })
        assertTrue(saveCommandCodeZdr(server.request, true))
        assertEquals("esperado {zdr: boolean}", assertFailsWith<ApiException> { saveCommandCodeZdr(server.request, false) }.detail)
        assertEquals<List<Pair<String, String?>>>(listOf(COMMANDCODE_ZDR_PATH to """{"zdr":true}""", COMMANDCODE_ZDR_PATH to """{"zdr":false}"""), server.calls)
    }
}
