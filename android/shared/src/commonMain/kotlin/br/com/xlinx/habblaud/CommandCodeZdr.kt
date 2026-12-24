package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.parseNonZdrModels
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import br.com.xlinx.habblaud.data.wireJson
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Retenção zero (ZDR) das sessões do Command Code que o Habblaud abre; gravada no servidor. */
internal const val COMMANDCODE_ZDR_PATH = "/api/cast/commandcode"

internal fun commandCodeZdrBody(on: Boolean) = buildJsonObject { put("zdr", on) }

internal fun commandCodeZdr(body: String): Boolean? =
    (wireJson.parseToJsonElement(body).jsonObject["zdr"] as? JsonPrimitive)?.booleanOrNull

internal typealias ApiRequest = suspend (path: String, body: JsonObject?) -> String

/** null = a opção fica escondida (fonte desligada, sem a trava do elenco ou servidor antigo). */
internal suspend fun loadCommandCodeZdr(request: ApiRequest): Boolean? = try {
    commandCodeZdr(request(COMMANDCODE_ZDR_PATH, null))
} catch (e: ApiException) {
    if (e.status == 401) throw e
    null
}

/** Grava e devolve o valor confirmado pelo servidor. */
internal suspend fun saveCommandCodeZdr(request: ApiRequest, on: Boolean): Boolean =
    commandCodeZdr(request(COMMANDCODE_ZDR_PATH, commandCodeZdrBody(on))) ?: on

/** Modelos que o Command Code anunciou ao servidor; vazio em servidor antigo, que só devolve `zdr`. */
internal data class CommandCodeModels(val models: List<String>, val nonZdr: Set<String>)
internal fun parseCommandCodeModels(body: String): CommandCodeModels {
    val root = wireJson.parseToJsonElement(body).jsonObject
    val models = (root["models"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()
    return CommandCodeModels(models, parseNonZdrModels(root["nonZdrModels"]))
}
/** Falha aqui não impede chamar o contato: abre com o padrão do CLI. */
internal suspend fun loadCommandCodeModels(request: ApiRequest): CommandCodeModels = try {
    parseCommandCodeModels(request(COMMANDCODE_ZDR_PATH, null))
} catch (e: ApiException) {
    if (e.status == 401) throw e
    CommandCodeModels(emptyList(), emptySet())
}
