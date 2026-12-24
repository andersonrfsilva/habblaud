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
        assertEquals(true, loadCommandCodeSettings(server.request)?.zdr)
        assertNull(loadCommandCodeSettings(server.request)?.zdr)
        assertNull(loadCommandCodeSettings(server.request)?.zdr)
        assertEquals(401, assertFailsWith<ApiException> { loadCommandCodeSettings(server.request)?.zdr }.status)
        assertEquals<List<Pair<String, String?>>>(List(4) { COMMANDCODE_ZDR_PATH to null }, server.calls)
    }

    @Test fun suggestionsAreHiddenOnOldServersAndCarryTheBlockReason() = runTest {
        val server = Server(
            { """{"zdr":false}""" },
            { """{"zdr":false,"suggestions":true}""" },
            { """{"zdr":false,"suggestions":true,"suggestionsBlocked":"price"}""" },
        )
        assertNull(loadCommandCodeSettings(server.request)?.suggestions)
        assertEquals(CommandCodeSettings(false, true), loadCommandCodeSettings(server.request))
        assertEquals("price", loadCommandCodeSettings(server.request)?.blocked)
        for (reason in listOf("price", "zdr", "catalog", "limit")) assertNotNull(suggestionsBlockedReason(reason))
        assertNull(suggestionsBlockedReason(null))
    }

    @Test fun eachSwitchPostsAndAppliesOnlyItsOwnField() = runTest {
        var state = CommandCodeSettings(zdr = false, suggestions = false)
        val server = Server(
            // Respostas com o outro campo velho: não podem desfazer a outra escolha.
            { """{"zdr":true,"suggestions":false}""" },
            { """{"zdr":false,"suggestions":true,"suggestionsBlocked":"limit"}""" },
            { throw apiError(400, null, """{"error":"recusado"}""") },
        )
        suspend fun save(option: CommandCodeOption, on: Boolean) =
            saveCommandCodeOption(server.request, option, on, { state }) { state = it }
        save(CommandCodeOption.Zdr, true)
        save(CommandCodeOption.Suggestions, true)
        assertEquals(CommandCodeSettings(true, true, "limit"), state)
        assertEquals("recusado", assertFailsWith<ApiException> { save(CommandCodeOption.Suggestions, false) }.detail)
        assertEquals(CommandCodeSettings(true, true, "limit"), state)
        assertEquals(
            listOf("""{"zdr":true}""", """{"suggestions":true}""", """{"suggestions":false}"""),
            server.calls.map { it.second },
        )
    }
}
