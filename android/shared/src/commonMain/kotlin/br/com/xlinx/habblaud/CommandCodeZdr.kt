package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.parseNonZdrModels
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import br.com.xlinx.habblaud.data.wireJson
import br.com.xlinx.habblaud.resources.*
import org.jetbrains.compose.resources.StringResource
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Retenção zero (ZDR) e sugestões do Command Code; gravadas no servidor. */
internal const val COMMANDCODE_ZDR_PATH = "/api/cast/commandcode"

/** Opções do Command Code no servidor; `suggestions` nulo = servidor antigo, sem a opção. */
internal data class CommandCodeSettings(val zdr: Boolean, val suggestions: Boolean? = null, val blocked: String? = null)

/** Cada interruptor grava e aplica só o próprio campo, para um não sobrescrever o outro. */
internal enum class CommandCodeOption(val field: String) { Zdr("zdr"), Suggestions("suggestions") }

internal fun CommandCodeSettings.value(option: CommandCodeOption) =
    if (option == CommandCodeOption.Zdr) zdr else suggestions

internal fun commandCodeSettings(body: String): CommandCodeSettings? {
    val root = wireJson.parseToJsonElement(body).jsonObject
    fun flag(name: String) = (root[name] as? JsonPrimitive)?.booleanOrNull
    return CommandCodeSettings(
        flag("zdr") ?: return null, flag("suggestions"),
        (root["suggestionsBlocked"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
    )
}

internal typealias ApiRequest = suspend (path: String, body: JsonObject?) -> String

/** null = a opção fica escondida (fonte desligada, sem a trava do elenco ou servidor antigo). */
internal suspend fun loadCommandCodeSettings(request: ApiRequest): CommandCodeSettings? = try {
    commandCodeSettings(request(COMMANDCODE_ZDR_PATH, null))
} catch (e: ApiException) {
    if (e.status == 401) throw e
    null
}

/** Por que o servidor parou de pedir sugestões; nulo = sem bloqueio. */
internal fun suggestionsBlockedReason(blocked: String?): StringResource? = when (blocked) {
    "price" -> Res.string.suggestions_blocked_price
    "zdr" -> Res.string.suggestions_blocked_zdr
    "catalog" -> Res.string.suggestions_blocked_catalog
    "limit" -> Res.string.suggestions_blocked_limit
    else -> null
}

/** Mostra o valor escolhido na hora e fica com o confirmado pelo servidor; se a gravação falhar, volta e relança. */
internal suspend fun saveCommandCodeOption(
    request: ApiRequest, option: CommandCodeOption, on: Boolean,
    current: () -> CommandCodeSettings?, publish: (CommandCodeSettings) -> Unit,
) {
    val previous = current()?.value(option) ?: return
    fun apply(value: Boolean, saved: CommandCodeSettings? = null) {
        val now = current() ?: return
        publish(
            if (option == CommandCodeOption.Zdr) now.copy(zdr = value)
            else now.copy(suggestions = value, blocked = if (saved != null) saved.blocked else now.blocked),
        )
    }
    apply(on)
    try {
        val saved = commandCodeSettings(request(COMMANDCODE_ZDR_PATH, buildJsonObject { put(option.field, on) }))
        apply(saved?.value(option) ?: on, saved)
    } catch (e: Exception) {
        apply(previous)
        throw e
    }
}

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
