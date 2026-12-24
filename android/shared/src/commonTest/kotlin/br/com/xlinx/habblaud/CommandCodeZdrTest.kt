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

    private val cheap = SuggestionModel("Qwen/Qwen3.7-Flash", 0.03, 0.13)
    private val other = SuggestionModel("x/free", 0.0, 0.0)
    private fun reply(model: String, price: Double = 0.03, blocked: String = "") =
        """{"zdr":true,"suggestions":true$blocked,"suggestionsModel":{"id":"$model","input":$price,"output":0.13},"suggestionsModels":[{"id":"Qwen/Qwen3.7-Flash","input":0.05,"output":0.13},{"id":"x/free","input":0,"output":0},{"id":"sem-preco"}]}"""

    @Test fun modelChoiceIsAbsentOnOldServersAndCanBeAnEmptyList() {
        assertNull(commandCodeSettings("""{"zdr":true,"suggestions":true}""")?.model)
        val empty = commandCodeSettings("""{"zdr":true,"suggestions":true,"suggestionsModel":{"id":"m","input":0.03,"output":0.13},"suggestionsModels":[]}""")
        assertEquals("m", empty?.model?.id)
        assertEquals(emptyList(), empty?.models)
        val listed = commandCodeSettings(reply("x/free", 0.0))!!
        assertEquals(listOf("Qwen/Qwen3.7-Flash", "x/free"), listed.models.map { it.id })
        assertEquals(0.255, cheap.thousandSuggestions, 1e-9)
        assertTrue(other.free)
    }

    @Test fun choosingAgainAcceptsTheNewPriceAndKeepsTheSwitches() = runTest {
        var state = commandCodeSettings(reply(cheap.id, blocked = ""","suggestionsBlocked":"price""""))!!.copy(zdr = false)
        val server = Server({ reply(cheap.id, 0.05) })
        saveCommandCodeModel(server.request, state.models.first(), { state }) { state = it }
        assertEquals(0.05, state.model?.input)
        assertNull(state.blocked)
        assertFalse(state.zdr)
        assertEquals("""{"suggestionsModel":{"id":"Qwen/Qwen3.7-Flash","input":0.05,"output":0.13}}""", server.calls.single().second)
    }

    @Test fun refusedChoiceReloadsTheListAndFailedSaveRollsBack() = runTest {
        var state = commandCodeSettings(reply(cheap.id))!!.copy(models = emptyList())
        val server = Server(
            { throw apiError(409, null, """{"error":"o preço mudou"}""") },
            { reply(cheap.id) },
            { throw apiError(500, null, """{"error":"falhou"}""") },
        )
        val choose = suspend { saveCommandCodeModel(server.request, other, { state }) { state = it } }
        assertEquals("o preço mudou", assertFailsWith<ApiException> { choose() }.detail)
        assertEquals(cheap, state.model)
        assertEquals(2, state.models.size)
        assertNull(server.calls[1].second)
        assertEquals("falhou", assertFailsWith<ApiException> { choose() }.detail)
        assertEquals(cheap, state.model)
        assertEquals(3, server.calls.size)
    }
}
