package br.com.xlinx.habblaud.data

import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.jsonObject

/** Menor busca que o servidor aceita em GET /api/sessions/search. */
const val SESSION_SEARCH_MIN = 2

/** Sessão em que a busca achou a frase num prompt (`role` = "user") ou numa resposta; `snippet` tem uma linha. */
data class SessionSearchHit(val key: SessionKey, val role: String, val snippet: String, val count: Int)

/** Busca nos prompts e respostas das sessões da janela de Recentes do degrau `step`. */
suspend fun HabblaudApi.searchSessions(query: String, step: Int): List<SessionSearchHit> =
    parseSessionSearch(request("/api/sessions/search?q=${query.encodeURLParameter()}" + if (step == 1) "" else "&step=$step"), origin)

internal fun parseSessionSearch(json: String, origin: String): List<SessionSearchHit> =
    wireJson.parseToJsonElement(json).jsonObject.objects("hits").mapNotNull { hit ->
        val account = hit.string("account") ?: return@mapNotNull null
        val sessionId = hit.string("sessionId") ?: return@mapNotNull null
        SessionSearchHit(
            SessionKey(origin, hit.string("provider") ?: "claude", account, sessionId),
            hit.string("role") ?: "assistant",
            hit.string("snippet").orEmpty(),
            hit.string("count")?.toIntOrNull() ?: 1,
        )
    }
