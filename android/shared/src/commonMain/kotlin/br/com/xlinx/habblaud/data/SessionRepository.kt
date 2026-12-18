package br.com.xlinx.habblaud.data

import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.JsonPrimitive

/** Personagem dono de uma sessão omp encerrada: o único membro do elenco cujo `last` aponta para ela. */
internal fun castOwner(cast: List<JsonObject>, key: SessionKey): JsonObject? = cast.filter { member ->
    (key.provider == "omp" || key.provider == "zeroclaw") &&
        (member.string("provider") == null || member.string("provider") == key.provider) &&
        (member.string("account") == null || member.string("account") == key.account) &&
        (member["last"] as? JsonObject)?.values?.any { value -> value.toString().trim('"') == key.sessionId } == true
}.singleOrNull()

/**
 * O servidor mantém a sessão encerrada no snapshot por ~20 s com status "offline": ela já é histórico (pode ser
 * retomada) e o personagem já está livre, como na web; o agentId dela não vale mais para mensagens nem dispensa.
 */
internal fun liveOrClosed(item: SessionItem): SessionItem =
    if (item.status == "offline") item.copy(agentId = null, canMessage = false) else item

internal fun recentIsStale(before: Collection<SessionItem>, now: Collection<SessionItem>, recent: Collection<SessionItem>): Boolean =
    before.any { previous -> now.none { it.key == previous.key } && recent.none { it.key == previous.key } }

private fun parseStats(agent: JsonObject): SessionStats? {
    val stats = agent["stats"] as? JsonObject ?: return null
    fun count(name: String): Long? = stats.string(name)?.toLongOrNull()?.takeIf { it >= 0 }
    return SessionStats(
        tokensIn = count("tokensIn"),
        tokensOut = count("tokensOut"),
        costUSD = stats.string("costUSD")?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 },
        toolCalls = count("toolCalls"),
        linesAdded = count("linesAdded"),
        linesRemoved = count("linesRemoved"),
        subagents = count("subagents"),
    )
}

private fun JsonObject.startedAt(serverTime: Long): Long? =
    string("startedAt")?.toLongOrNull()?.takeIf { it > 0 }?.let { localTime(it, serverTime) }

private fun JsonObject?.contextTokens(): Long? = this?.string("tokens")?.toLongOrNull()?.takeIf { it >= 0 }
private fun JsonObject?.contextWindow(): Long? = this?.string("window")?.toLongOrNull()?.takeIf { it > 0 }

private fun JsonObject.parseContextParts(tokens: Long?): ContextParts? {
    val parts = this["parts"] as? JsonObject ?: return null
    var remaining = tokens ?: return null
    fun count(name: String, maximum: Long): Long? =
        (parts[name] as? JsonPrimitive)?.longOrNull?.takeIf { it in 0..maximum }
    val system = count("system", remaining) ?: return null
    remaining -= system
    val user = count("user", remaining) ?: return null
    remaining -= user
    val assistant = count("assistant", remaining) ?: return null
    remaining -= assistant
    val thinking = count("thinking", remaining) ?: return null
    remaining -= thinking
    val tools = count("tools", remaining) ?: return null
    if (tools != remaining) return null
    return ContextParts(system, user, assistant, thinking, tools)
}

/** Subagentes e advisors trabalhando agora, por agente principal; quem terminou ou parou não entra. */
internal fun activeSubagents(agents: List<JsonObject>, serverTime: Long = 0): Map<String, List<SubAgent>> = agents
    .filter { it.string("kind") == "sub" && it.string("status") == "working" }
    .mapNotNull { o ->
        val parent = o.string("parentId") ?: return@mapNotNull null
        val id = o.string("id") ?: return@mapNotNull null
        val activity = (o["activity"] as? JsonObject)?.let { it.string("summary") ?: it.string("text") }
        val context = o["context"] as? JsonObject
        val contextTokens = context.contextTokens()
        parent to SubAgent(id, o.string("name") ?: id, parseAvatar(o), o.string("role") == "__advisor", activity,
            role = o.string("role"), task = o.string("title"), status = o.string("status"),
            statusSince = o.string("statusSince")?.toLongOrNull()?.takeIf { it > 0 }?.let { localTime(it, serverTime) },
            lastAt = o.string("lastEventAt")?.toLongOrNull(), model = o.string("model"), thinking = o.string("thinking"),
            contextTokens = contextTokens,
            contextWindow = context.contextWindow(), sessionId = o.string("sessionId"),
            stats = parseStats(o), startedAt = o.startedAt(serverTime), gitBranch = o.string("gitBranch"),
            contextParts = context?.parseContextParts(contextTokens))
    }
    .groupBy({ it.first }, { it.second })

class SessionRepository(private val api: HabblaudApi) {
    private var recent = emptyList<SessionItem>()
    private var open = emptyList<SessionItem>()
    private var cast = emptyList<JsonObject>()
    var recentStale = false
        private set
    var recentWindow: RecentWindow? = null
        private set
    var terminalAllowed = false
        private set
    var messagesAllowed = false
        private set
    var messageGuard = false
        private set
    var permissionsAllowed = false
        private set
    /** Relógio do servidor no último snapshot: as marcas de "lido" usam ele, não o do celular (as respostas também). */
    var serverTime = 0L
        private set

    suspend fun refresh(step: Int = 1) {
        val access = wireJson.parseToJsonElement(api.access()).jsonObject
        terminalAllowed = access.flag("terminal")
        messagesAllowed = access.flag("messages")
        messageGuard = access.flag("messageSessionGuard")
        permissionsAllowed = access.flag("permissions")
        refreshRecent(step)
        cast = if (terminalAllowed) try {
            wireJson.parseToJsonElement(api.request("/api/cast")).jsonObject.objects("members")
        } catch (e: ApiException) { if (e.status == 403 || e.status == 404) emptyList() else throw e } else emptyList()
    }

    suspend fun refreshRecent(step: Int = 1): Boolean {
        val response = if (terminalAllowed) {
            val path = "/api/sessions/recent" + if (step == 1) "" else "?step=$step"
            try {
                wireJson.parseToJsonElement(api.request(path)).jsonObject
            } catch (e: ApiException) {
                if (e.status != 403) throw e
                terminalAllowed = false
                null
            }
        } else null
        recent = response?.objects("sessions").orEmpty().mapNotNull { parseSessionItem(it, api.origin, null, serverTime) }
        recentWindow = response?.let { root ->
            RecentWindow(step, root.string("days")?.toIntOrNull() ?: 7, root.string("maxStep")?.toIntOrNull() ?: 1)
        }
        recentStale = false
        return response != null
    }

    fun snapshot(data: String): List<SessionItem> = snapshot(wireJson.parseToJsonElement(data).jsonObject)

    internal fun snapshot(root: JsonObject): List<SessionItem> {
        serverTime = root.string("serverTime")?.toLongOrNull() ?: serverTime
        val rooms = root.objects("rooms").associate { it.string("id") to (it.string("path") ?: it.string("name")) }
        val agents = root.objects("agents")
        val subs = activeSubagents(agents, serverTime)
        val next = agents.filter { it.string("kind") == "main" && it.string("parentId") == null }.mapNotNull { agent ->
            parseSessionItem(agent, api.origin, rooms[agent.string("roomId")], serverTime)
                ?.let { it.copy(subagents = it.agentId?.let(subs::get).orEmpty(), resumeProject = if (it.key.provider == "omp") agent.string("cwd") else it.resumeProject) }?.let(::liveOrClosed)
        }
        if (recentIsStale(open, next, recent)) recentStale = true
        open = next
        return sessions()
    }

    fun sessions(): List<SessionItem> {
        val live = open.associateBy { it.key }
        val historical = recent.associateBy { it.key }
        return open.map { item ->
            val previous = historical[item.key]
            val closed = item.agentId == null
            item.copy(
                project = item.project ?: previous?.project,
                resumeProject = item.resumeProject ?: previous?.resumeProject,
                lastAt = if (closed) previous?.lastAt ?: item.lastAt else item.lastAt ?: previous?.lastAt,
                title = if (item.title == item.characterName) previous?.title ?: item.title else item.title,
                startedAt = if (closed) previous?.startedAt ?: item.startedAt else item.startedAt,
                transcriptSize = if (closed) previous?.transcriptSize ?: item.transcriptSize else item.transcriptSize,
            )
        } + recent.filterNot { live.containsKey(it.key) }.map { item ->
            val match = castOwner(cast, item.key)
            item.copy(agentId = null, avatar = match?.let(::parseAvatar), cast = match?.string("id"), characterName = match?.string("name"))
        }
    }
}

internal data class SessionSummary(
    val title: String?,
    val project: String?,
    val firstAt: Long?,
    val lastAt: Long?,
    val size: Long?,
    val model: String?,
    val thinking: String?,
    val gitBranch: String?,
    val stats: SessionStats?,
    val contextTokens: Long?,
    val contextWindow: Long?,
    val tasks: List<AgentTask>,
    /** omp: todos os subagentes que a sessão chamou, inclusive os que já terminaram. */
    val subagents: List<SubagentSummary> = emptyList(),
)

/** Subagente lido do transcript dele no servidor; o contexto é o do último turno. */
internal data class SubagentSummary(val name: String, val sessionId: String?, val model: String?, val lastAt: Long?, val contextTokens: Long?, val contextWindow: Long?)

internal suspend fun HabblaudApi.sessionSummary(key: SessionKey): SessionSummary =
    parseSessionSummary(request("/api/sessions/${key.account.encodeURLPathPart()}/${key.sessionId.encodeURLPathPart()}/summary"))

private fun JsonObject.timestamp(name: String): Long? =
    string(name)?.toDoubleOrNull()?.takeIf { it >= 1 && it < Long.MAX_VALUE.toDouble() }?.toLong()

internal fun parseSessionSummary(body: String): SessionSummary {
    val o = wireJson.parseToJsonElement(body).jsonObject
    val context = o["context"] as? JsonObject
    return SessionSummary(
        title = o.string("title")?.takeIf { it.isNotBlank() },
        project = o.string("project")?.takeIf { it.isNotBlank() },
        firstAt = o.timestamp("firstAt"),
        lastAt = o.timestamp("lastAt"),
        size = o.string("size")?.toLongOrNull()?.takeIf { it >= 0 },
        model = o.string("model")?.takeIf { it.isNotBlank() },
        thinking = o.string("thinking")?.takeIf { it.isNotBlank() },
        gitBranch = o.string("gitBranch")?.takeIf { it.isNotBlank() },
        stats = parseStats(o),
        contextTokens = context.contextTokens(),
        contextWindow = context.contextWindow(),
        tasks = parseAgentTasks(o["tasks"]),
        subagents = o.objects("subagents").mapNotNull { sub ->
            val subContext = sub["context"] as? JsonObject
            SubagentSummary(
                name = sub.string("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null,
                sessionId = sub.string("sessionId")?.takeIf { it.isNotBlank() },
                model = sub.string("model")?.takeIf { it.isNotBlank() },
                lastAt = sub.timestamp("lastAt"),
                contextTokens = subContext.contextTokens(),
                contextWindow = subContext.contextWindow(),
            )
        },
    )
}

internal fun parseSessionItem(o: JsonObject, origin: String, project: String?, serverTime: Long): SessionItem? {
    val account = o.string("account") ?: return null
    val id = o.string("sessionId") ?: return null
    val key = SessionKey(origin, o.string("provider") ?: "claude", account, id)
    val agent = o.string("id") ?: o.string("agentId")
    val activity = (o["activity"] as? JsonObject)?.let { it.string("summary") ?: it.string("text") ?: it.string("description") }
    val permission = o["permission"] as? JsonObject
    val context = o["context"] as? JsonObject
    val contextTokens = context.contextTokens()
    val hasBinding = key.provider == "omp" && o.containsKey("projectBinding")
    val binding = if (hasBinding) o["projectBinding"] as? JsonObject else null
    val boundRoot = binding?.takeIf { it.string("state") == "bound" }?.string("root")?.takeIf { it.startsWith('/') }
    val displayProject = boundRoot ?: project ?: o.string("project")
    val resumeProject = if (hasBinding) o.string("cwd") ?: o.string("project")
        else if (key.provider == "omp") o.string("cwd") ?: project ?: o.string("project")
        else project ?: o.string("project")
    val lastAt = o.timestamp("lastEventAt") ?: o.timestamp("lastAt")
    return SessionItem(key, agent, o.string("title") ?: o.string("name") ?: id, displayProject, o.string("status"), activity, permission != null, o.string("name"), o.flag("canMessage"), permission?.string("id"), lastAt, parseAvatar(o), o.string("cast"), o.flag("castOpened"), permission?.objects("questions")?.isNotEmpty() == true, o.string("name")?.takeIf { o.string("kind") == "main" },
        contextTokens = contextTokens, contextWindow = context.contextWindow(),
        resumeProject = resumeProject, hasProjectBinding = hasBinding,
        model = o.string("model"), thinking = o.string("thinking"),
        models = (o["models"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty(),
        modelPrices = parseModelPrices(o["modelPrices"]),
        modelIntelligence = parseModelIntelligence(o["modelIntelligence"]),
        nonZdrModels = parseNonZdrModels(o["nonZdrModels"]),
        modelCatalog = o.string("modelCatalog"),
        skillsAvailable = key.provider == "omp" && o.string("kind") == "main" && o.string("parentId") == null &&
            o["skillsAvailable"] == kotlinx.serialization.json.JsonPrimitive(true),
        replies = (o["replies"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.longOrNull }.orEmpty(),
        roomId = o.string("roomId"),
        statusSince = o.string("statusSince")?.toLongOrNull()?.takeIf { it > 0 }?.let { localTime(it, serverTime) },
        role = o.string("role"), tasks = parseAgentTasks(o["tasks"]),
        stats = parseStats(o), startedAt = o.startedAt(serverTime) ?: o.string("firstAt")?.toLongOrNull()?.takeIf { it > 0 },
        gitBranch = o.string("gitBranch"), contextParts = context?.parseContextParts(contextTokens),
        transcriptSize = o.string("size")?.toLongOrNull()?.takeIf { it >= 0 },
        predictions = if (o.string("kind") == "main" && o.string("parentId") == null) {
            (o["prediction"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()
        } else emptyList())
}

/**
 * Horário do servidor no relógio do celular, para o cronômetro da linha de estado. A diferença (atraso da rede incluso)
 * vai arredondada ao segundo: sem isso o valor mudaria a cada snapshot e a lista recomporia à toa.
 */
internal fun localTime(server: Long, serverNow: Long, now: Long = io.ktor.util.date.getTimeMillis()): Long =
    if (serverNow <= 0) server else server + kotlin.math.floor((now - serverNow) / 1000.0 + 0.5).toLong() * 1000

internal fun parseAvatar(o: JsonObject): Avatar? {
    val seed = o.string("seed")?.toLongOrNull()?.takeIf { it in 0..0xffffffffL } ?: return null
    val look = o.string("look")?.takeIf { it == "f" || it == "m" } ?: return null
    return Avatar(seed, look, if (o.string("kind") == "sub") "sub" else "main", (o["parts"] as? JsonObject)?.toString())
}
