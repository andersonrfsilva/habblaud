package br.com.xlinx.habblaud.data

import br.com.xlinx.habblaud.THINKING_LEVELS
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Papéis do omp que as Configurações trocam (modelRoles global da conta padrão do servidor); igual a OMP_EDITABLE_ROLES. */
val EDITABLE_ROLES = listOf("default", "smol", "slow", "vision", "plan", "commit", "tiny", "memory", "task", "advisor", "widget", "image", "web", "speech", "dictation", "judge")

/** Preset de papéis do omp (`modelPresets.<nome>`): os papéis e, se gravado, o raciocínio padrão. */
data class RolePreset(val roles: Map<String, String>, val thinking: String?)

/** Mesma regra de nome do servidor (OMP_PRESET_NAME). */
val PRESET_NAME = Regex("^[a-zA-Z][\\w-]{0,39}$")

/** `presets` de GET /api/cast/roles, em ordem de nome. */
fun parseRolePresets(raw: kotlinx.serialization.json.JsonElement?): Map<String, RolePreset>? {
    val o = raw as? kotlinx.serialization.json.JsonObject ?: return null
    return o.mapNotNull { (name, v) ->
        val p = v as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
        val roles = (p["modelRoles"] as? kotlinx.serialization.json.JsonObject)?.mapNotNull { (role, value) -> (value as? JsonPrimitive)?.takeIf { it.isString }?.let { role to it.content } }?.toMap() ?: return@mapNotNull null
        name to RolePreset(roles, (p["defaultThinkingLevel"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    }.sortedBy { it.first.lowercase() }.toMap()
}

/** Preset cujos papéis são exatamente os atuais (o raciocínio padrão não chega ao app, então não entra na conta). */
fun activePreset(roles: Map<String, String>?, presets: Map<String, RolePreset>?): String? =
    if (roles == null) null else presets?.entries?.firstOrNull { it.value.roles == roles }?.key

/** `provedor/modelo` sem espaço nem controle: o mesmo formato que o servidor aceita para um papel. */
val ROLE_MODEL = Regex("^[A-Za-z0-9][\\w.-]*/[^\\s\\x00-\\x1f\\x7f]{1,200}$")

/** `provedor/modelo:nível` em (modelo, nível); sem um nível conhecido no fim, o `:` é parte do modelo. */
fun splitRole(value: String): Pair<String, String?> {
    val i = value.lastIndexOf(':')
    val level = if (i > value.lastIndexOf('/')) value.substring(i + 1) else null
    return if (level in THINKING_LEVELS) value.substring(0, i) to level else value to null
}

fun joinRole(model: String, level: String?): String = if (level == null) model else "$model:$level"

/** Modelos que os agentes omp abertos anunciam (`models` de cada um no snapshot), sem repetição e em ordem. */
fun snapshotModels(snapshot: String): List<String> =
    wireJson.parseToJsonElement(snapshot).jsonObject.objects("agents").flatMap { agent ->
        (agent["models"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()
    }.distinct().sorted()

data class ModelCatalog(
    val version: String,
    val models: List<String>,
    val prices: Map<String, ModelPrice>,
    val intelligence: Map<String, Int>,
    val nonZdrModels: Set<String>,
)

fun parseModelCatalog(body: String): ModelCatalog {
    val root = wireJson.parseToJsonElement(body).jsonObject
    return ModelCatalog(
        requireNotNull(root.string("version")),
        (root["models"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty(),
        parseModelPrices(root["modelPrices"]),
        parseModelIntelligence(root["modelIntelligence"]),
        parseNonZdrModels(root["nonZdrModels"]),
    )
}

internal fun parseNonZdrModels(raw: kotlinx.serialization.json.JsonElement?): Set<String> =
    (raw as? JsonArray)?.mapNotNullTo(mutableSetOf<String>()) {
        (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
    }.orEmpty()

private val PROVIDER_LABELS = mapOf(
    "anthropic" to "Anthropic",
    "commandcode" to "Command Code",
    "xlinx" to "XLinx",
    "openai" to "OpenAI",
    "openai-codex" to "OpenAI Codex",
    "google" to "Google",
    "google-antigravity" to "Google Antigravity",
    "openrouter" to "OpenRouter",
    "deepseek" to "DeepSeek",
    "meta" to "Meta",
    "meta-llama" to "Meta Llama",
    "mistralai" to "Mistral",
    "moonshotai" to "Moonshot",
    "qwen" to "Qwen",
    "x-ai" to "xAI",
    "z-ai" to "Z.ai",
    "cohere" to "Cohere",
    "minimax" to "MiniMax",
    "nvidia" to "NVIDIA",
    "xiaomi" to "Xiaomi",
)

/** Nome do provedor para mostrar (`openrouter/anthropic` -> "OpenRouter · Anthropic"; desconhecido -> o id). */
fun providerLabel(id: String): String =
    if ('/' in id) "${providerLabel(id.substringBefore('/'))} · ${providerLabel(id.substringAfter('/'))}"
    else PROVIDER_LABELS[id] ?: id

private fun rawModelName(model: String): String = model.substringAfterLast('/')

private val MODEL_WORD_CASE = mapOf("deepseek" to "DeepSeek", "minimax" to "MiniMax", "glm" to "GLM", "vl" to "VL", "gpt" to "GPT")
private val MODEL_WORD_SEPARATOR = Regex("[-_\\s]+")
private val MODEL_SIZE = Regex("\\d+[bB]")
private val CLAUDE_LEGACY = Regex("^claude-(\\d+(?:[.-]\\d+)*)-([a-z]+)(?=-|$)")
private val CLAUDE_VERSION = Regex("^claude-([a-z]+)-(\\d+(?:-\\d+)+)(?=-|$)")

private fun modelWordsLabel(value: String): String = value.split(MODEL_WORD_SEPARATOR).filter { it.isNotEmpty() }.joinToString(" ") { word ->
    MODEL_WORD_CASE[word.lowercase()] ?: if (MODEL_SIZE.matches(word)) word.uppercase() else word.replaceFirstChar { it.uppercaseChar() }
}

/** Nome legível da opção, sem o provedor, preservando versão, data e variantes. */
fun modelOptionLabel(model: String): String {
    val parts = rawModelName(model).split(':')
    val date = DATED.find(parts.first())?.value
    var name = if (date == null) parts.first() else parts.first().removeSuffix(date)
    name = CLAUDE_LEGACY.replace(name) { "claude-${it.groupValues[2]}-${it.groupValues[1].replace('-', '.')}" }
    name = CLAUDE_VERSION.replace(name) { "claude-${it.groupValues[1]}-${it.groupValues[2].replace('-', '.')}" }
    val label = modelWordsLabel(name).let { if (name.startsWith("gpt-", ignoreCase = true)) it.replaceFirst("GPT ", "GPT-") else it }
    return (listOf(label) + listOfNotNull(date?.removePrefix("-")) + parts.drop(1).map(::modelWordsLabel)).joinToString(" · ")
}

/** Preço de um modelo em US$ por 1M tokens (entrada e saída), informado pelo mod do omp ou do Command Code. */
data class ModelPrice(val input: Double, val output: Double)

/** `modelPrices` do agente no snapshot: só entradas com os dois números finitos >= 0. */
fun parseModelPrices(raw: kotlinx.serialization.json.JsonElement?): Map<String, ModelPrice> =
    (raw as? kotlinx.serialization.json.JsonObject)?.mapNotNull { (id, v) ->
        val o = v as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
        val input = (o["input"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
        val output = (o["output"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
        if (input == null || output == null || !input.isFinite() || !output.isFinite() || input < 0 || output < 0) null else id to ModelPrice(input, output)
    }?.toMap().orEmpty()

internal fun usd(value: Double): String {
    val milli = kotlin.math.round(value * 1000).toLong()
    val frac = (milli % 1000).toString().padStart(3, '0').trimEnd('0')
    return "$" + (milli / 1000) + if (frac.isEmpty()) "" else ".$frac"
}

/** `modelIntelligence` do agente no snapshot (Artificial Analysis Intelligence Index): só números finitos 0–100, arredondados. */
fun parseModelIntelligence(raw: kotlinx.serialization.json.JsonElement?): Map<String, Int> =
    (raw as? kotlinx.serialization.json.JsonObject)?.mapNotNull { (id, v) ->
        val n = (v as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
        if (n == null || !n.isFinite() || n < 0 || n > 100) null else id to kotlin.math.round(n).toInt()
    }?.toMap().orEmpty()

/** Sufixo da opção do seletor: ` · $0.15 / $0.6`; os dois zero = ` · <free>`; sem preço = ""; com índice, ` · IA <n>` no fim. */
fun modelPriceSuffix(price: ModelPrice?, free: String, intelligence: Int? = null): String = when {
    price == null -> ""
    price.input == 0.0 && price.output == 0.0 -> " · $free"
    else -> " · ${usd(price.input)} / ${usd(price.output)}"
} + if (intelligence == null) "" else " · IA $intelligence"

/**
 * Ordem "Preço" do seletor: entrada + saída crescente, depois entrada, depois id; sem preço vão para o fim na ordem original.
 * `keep` (o modelo atual) entra se faltar na lista.
 */
fun modelsByPrice(models: List<String>, prices: Map<String, ModelPrice>, keep: String? = null): List<String> {
    val ids = (models + listOfNotNull(keep)).distinct()
    val (priced, unpriced) = ids.partition { it in prices }
    return priced.sortedWith(compareBy<String>({ prices.getValue(it).input + prices.getValue(it).output }, { prices.getValue(it).input }, { it })) + unpriced
}

/** "Provedor · modelo" para um id `provedor/modelo`; sem provedor, só o modelo. */
fun modelLabel(model: String) = if ('/' in model) "${providerLabel(modelGroupKey(model))} · ${modelOptionLabel(model)}" else modelOptionLabel(model)

internal fun modelPickerLabel(model: String, byPrice: Boolean, commandCode: Boolean, nonZdrModels: Set<String>, nonZdrLabel: String): String {
    val name = if (byPrice && !commandCode) modelLabel(model) else modelOptionLabel(model)
    return if (commandCode && model in nonZdrModels) "$name · $nonZdrLabel" else name
}

/** Família do modelo curto da sessão (`claude-opus-5-5`, `gpt-5.5`, `gemini-3-pro`) para o símbolo junto do avatar. */
fun modelBrand(model: String?): String? {
    val m = model?.lowercase()?.substringAfterLast('/') ?: return null
    return when {
        m.startsWith("claude") -> "claude"
        m.startsWith("gpt") || m.startsWith("codex") || Regex("^o\\d").containsMatchIn(m) -> "openai"
        m.startsWith("gemini") -> "gemini"
        else -> null
    }
}

private fun modelGroupKey(model: String): String {
    if ('/' !in model) return model.substringBefore('-')
    val root = model.substringBefore('/')
    val rest = model.substringAfter('/')
    if (root == "openrouter" && '/' in rest) {
        val vendor = rest.substringBefore('/').removePrefix("~")
        if (vendor.isNotEmpty()) return "$root/$vendor"
    }
    return root
}

/**
 * Opções do seletor de um papel ou sessão, agrupadas por provedor (e por fabricante no OpenRouter), com o nome do
 * modelo sem o prefixo do grupo. Some `:batch` em qualquer provedor; no OpenRouter, some também `:free`/`:extended`
 * e os apelidos `openrouter/~...`. Some a cópia datada (`-AAAAMMDD`) de um modelo que aparece sem data. Dentro do
 * grupo, por família, com a versão mais nova primeiro. `keep` (o modelo atual) fica sempre, mesmo que fosse sumir.
 */
fun roleModelGroups(models: List<String>, keep: String? = null, query: String = "", bare: Boolean = false): List<Pair<String, List<String>>> {
    // Papéis do omp exigem `provedor/modelo`; a sessão também aceita ids soltos (`bare`), agrupados pela família.
    val all = (models + listOfNotNull(keep)).filter { bare || '/' in it }.toSet()
    val terms = query.trim().lowercase().split(SPACES).filter { it.isNotEmpty() }
    val shown = all.filter { m ->
        val hiddenRouterVariant = m.startsWith("openrouter/") && (HIDDEN_VARIANT.containsMatchIn(m) || m.startsWith("openrouter/~"))
        val kept = m == keep || !(m.endsWith(":batch") || hiddenRouterVariant || DATED.find(m)?.let { all.contains(m.substring(0, it.range.first)) } == true)
        if (!kept) false
        else if (m == keep || terms.isEmpty()) true
        else {
            val group = modelGroupKey(m)
            val hay = "${providerLabel(group)} ${modelOptionLabel(m)} $m".lowercase()
            terms.all { hay.contains(it) }
        }
    }
    // A data não conta como versão: `opus-4-20250514` fica junto de `opus-4`, depois de `opus-4-8`.
    val key = { m: String -> undated(rawModelName(m)) }
    return shown.groupBy(::modelGroupKey).entries.sortedWith { a, b -> a.key.compareTo(b.key, ignoreCase = true) }
        .map { (provider, list) -> provider to list.sortedWith { a, b -> compareModelNames(key(a), key(b)).takeIf { it != 0 } ?: a.compareTo(b) } }
}

internal data class ModelPickerGroup(val provider: String, val latest: List<String>, val older: List<String>)

/** Seletor da sessão. O Command Code não mostra cabeçalhos, então junta tudo num grupo só, com um único "Ver mais". */
internal fun sessionModelGroups(models: List<String>, keep: String?, query: String, commandCode: Boolean): List<ModelPickerGroup> {
    val groups = modelPickerGroups(models, keep, query, bare = true)
    if (!commandCode || groups.isEmpty()) return groups
    return listOf(ModelPickerGroup("", groups.flatMap { it.latest }, groups.flatMap { it.older }))
}

internal fun modelPickerGroups(models: List<String>, keep: String?, query: String, bare: Boolean = false): List<ModelPickerGroup> =
    roleModelGroups(models, keep, query, bare).map { (provider, list) ->
        if (query.isNotEmpty()) ModelPickerGroup(provider, list, emptyList())
        else {
            val (latest, older) = latestModelVersions(list, keep)
            ModelPickerGroup(provider, latest, older)
        }
    }

/** Mantém a versão mais nova de cada família e o modelo atual, sem mudar a ordem das opções. */
internal fun latestModelVersions(models: List<String>, keep: String?): Pair<List<String>, List<String>> {
    val newest = mutableMapOf<List<String>, Int>()
    val families = models.map { model ->
        val words = mutableListOf<String>()
        val version = mutableListOf<Long>()
        for (token in undated(modelSortName(model).lowercase()).split(NAME_PARTS)) {
            if (token.isEmpty()) continue
            val number = token.toLongOrNull()
            // Datas de snapshot não contam como versão.
            if (number == null) words.add(token)
            else if (number < 10_000_000) version.add(number)
        }
        words to version
    }
    for ((index, family) in families.withIndex()) {
        val (words, version) = family
        val best = newest[words]
        if (best == null || compareVersions(version, families[best].second) > 0) newest[words] = index
    }
    val latest = mutableListOf<String>()
    val older = mutableListOf<String>()
    for ((index, model) in models.withIndex()) {
        if (model == keep || newest[families[index].first] == index) latest.add(model) else older.add(model)
    }
    return latest to older
}

private fun compareVersions(a: List<Long>, b: List<Long>): Int {
    for (i in 0 until minOf(a.size, b.size)) {
        val order = a[i].compareTo(b[i])
        if (order != 0) return order
    }
    return a.size.compareTo(b.size)
}

private fun modelSortName(model: String): String {
    val rest = model.substringAfter('/')
    if (model.startsWith("openrouter/")) {
        val vendor = rest.substringBefore('/')
        if (vendor.isNotEmpty() && !vendor.startsWith('~')) return rest.substringAfter('/')
    }
    return rest
}

private fun undated(model: String): String = model.replace(DATED, "")

private val DATED = Regex("-\\d{8}$")
private val NAME_PARTS = Regex("[^a-z0-9]+")
private val SPACES = Regex("\\s+")
private val HIDDEN_VARIANT = Regex(":(?:batch|free|extended)$")

/** Partes alfanuméricas em ordem; texto em ordem alfabética, número do maior para o menor (`opus-5-5` antes de `opus-4-8`). */
private fun compareModelNames(a: String, b: String): Int {
    val x = a.lowercase().split(NAME_PARTS).filter { it.isNotEmpty() }
    val y = b.lowercase().split(NAME_PARTS).filter { it.isNotEmpty() }
    for (i in 0 until minOf(x.size, y.size)) {
        val p = x[i].toLongOrNull(); val q = y[i].toLongOrNull()
        val c = when {
            p != null && q != null -> q.compareTo(p)
            p != null -> -1
            q != null -> 1
            else -> x[i].compareTo(y[i])
        }
        if (c != 0) return c
    }
    // Um continua o outro: versão a mais (`5` › `5-5`) vem antes; sufixo de variante (`flash` › `flash-lite`) vem depois.
    if (x.size == y.size) return a.compareTo(b)
    val longerFirst = (if (x.size > y.size) x[y.size] else y[x.size]).toLongOrNull() != null
    return if ((x.size > y.size) == longerFirst) -1 else 1
}
