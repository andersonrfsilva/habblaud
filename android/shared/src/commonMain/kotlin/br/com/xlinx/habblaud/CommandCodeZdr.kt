package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.parseNonZdrModels
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import br.com.xlinx.habblaud.data.wireJson
import br.com.xlinx.habblaud.resources.*
import org.jetbrains.compose.resources.StringResource
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Retenção zero (ZDR) e sugestões do Command Code; gravadas no servidor. */
internal const val COMMANDCODE_ZDR_PATH = "/api/cast/commandcode"

/** Opções do Command Code no servidor; `suggestions` nulo = servidor antigo, sem a opção. */
internal data class CommandCodeSettings(
    val zdr: Boolean, val suggestions: Boolean? = null, val blocked: String? = null,
    /** Modelo das sugestões e os tetos gravados; nulo = servidor antigo, sem a escolha. */
    val model: SuggestionModel? = null,
    /** O que dá para escolher, com o preço de agora; vazio até um Command Code informar a lista. */
    val models: List<SuggestionModel> = emptyList(),
)

/** Preços em US$ por 1M tokens. */
internal data class SuggestionModel(val id: String, val input: Double, val output: Double) {
    val free get() = input == 0.0 && output == 0.0
    /** Teto de 1.000 sugestões: até 2.000 tokens de entrada e 1.500 de saída cada (o raciocínio conta como saída). */
    val thousandSuggestions get() = 2 * input + 1.5 * output
}

private fun suggestionModel(raw: JsonElement?): SuggestionModel? {
    val o = raw as? JsonObject ?: return null
    fun price(name: String) = (o[name] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 }
    val id = (o["id"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content ?: return null
    return SuggestionModel(id, price("input") ?: return null, price("output") ?: return null)
}

/** Cada interruptor grava e aplica só o próprio campo, para um não sobrescrever o outro. */
internal enum class CommandCodeOption(val field: String) { Zdr("zdr"), Suggestions("suggestions"), Model("suggestionsModel") }

/** Valor do interruptor; o modelo não é um. */
internal fun CommandCodeSettings.value(option: CommandCodeOption) = when (option) {
    CommandCodeOption.Zdr -> zdr
    CommandCodeOption.Suggestions -> suggestions
    CommandCodeOption.Model -> null
}

internal fun commandCodeSettings(body: String): CommandCodeSettings? {
    val root = wireJson.parseToJsonElement(body).jsonObject
    fun flag(name: String) = (root[name] as? JsonPrimitive)?.booleanOrNull
    return CommandCodeSettings(
        flag("zdr") ?: return null, flag("suggestions"),
        (root["suggestionsBlocked"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
        suggestionModel(root["suggestionsModel"]),
        (root["suggestionsModels"] as? JsonArray).orEmpty().mapNotNull(::suggestionModel),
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
    "failed" -> Res.string.suggestions_blocked_failed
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

/**
 * Grava a escolha com o preço que a tela mostrou, que vira o teto. Se o servidor recusar porque o preço ou a lista
 * mudaram (409/422), volta, relê a lista e relança o motivo.
 */
internal suspend fun saveCommandCodeModel(
    request: ApiRequest, chosen: SuggestionModel,
    current: () -> CommandCodeSettings?, publish: (CommandCodeSettings) -> Unit,
) {
    val previous = current()?.model ?: return
    fun apply(from: CommandCodeSettings) {
        val now = current() ?: return
        publish(now.copy(model = from.model ?: now.model, models = from.models, blocked = from.blocked))
    }
    publish(current()!!.copy(model = chosen))
    try {
        val body = buildJsonObject {
            putJsonObject(CommandCodeOption.Model.field) {
                put("id", chosen.id); put("input", chosen.input); put("output", chosen.output)
            }
        }
        commandCodeSettings(request(COMMANDCODE_ZDR_PATH, body))?.let(::apply)
    } catch (e: Exception) {
        current()?.let { publish(it.copy(model = previous)) }
        if (e is ApiException && (e.status == 409 || e.status == 422)) {
            // Sem a releitura, o motivo da recusa continua valendo mais que a falha dela.
            try { loadCommandCodeSettings(request)?.let(::apply) }
            catch (reload: CancellationException) { throw reload }
            catch (_: Exception) { }
        }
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
