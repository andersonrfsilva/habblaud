package br.com.xlinx.habblaud.data

import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.*

internal data class Skill(val name: String, val description: String? = null)
internal data class SkillAccount(val origin: String, val account: String) {
    constructor(key: SessionKey) : this(key.origin, key.account)
}

internal fun ReadingState.skillAgent(item: SessionItem): String? {
    if (connection != "connected" || !messagesAllowed || !messageGuard || item.sub ||
        item.key.provider != "omp" || selected?.key != item.key) return null
    return sessions.firstOrNull {
        it.key == item.key && it.agentId == item.agentId && it.canMessage && it.skillsAvailable && !it.sub
    }?.agentId
}

private val skillNamePattern = Regex("[\\p{L}\\p{M}\\p{N}_.:~-]+(?:/[\\p{L}\\p{M}\\p{N}_.:~-]+)?")
private val dotSegments = setOf(".", "..")
private fun validSkillName(name: String) = name.length <= 160 && skillNamePattern.matches(name) &&
    name.substringBefore('/') !in dotSegments && name.substringAfter('/') !in dotSegments
private fun JsonElement?.strictString() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal suspend fun HabblaudApi.skills(agent: String, session: SessionKey): List<Skill> = parseSkills(
    request("/api/skills?agent=${agent.encodeURLParameter()}&expectedSessionId=${session.sessionId.encodeURLParameter()}"),
    session.sessionId,
)

internal fun parseSkills(body: String, expectedSessionId: String): List<Skill> {
    val response = wireJson.parseToJsonElement(body).jsonObject
    if (response["sessionId"].strictString() != expectedSessionId) throw ApiException(409, code = "session_changed")
    val entries = response.getValue("skills").jsonArray
    require(entries.size <= 256)
    return entries.map { entry ->
        val row = entry.jsonObject
        val name = requireNotNull(row["name"].strictString())
        require(validSkillName(name))
        val description = row["description"].strictString()?.takeIf {
            it.length <= 256 && it.none { ch -> ch == '\n' || ch == '\r' || ch == '\u2028' || ch == '\u2029' }
        }
        Skill(name, description)
    }.distinctBy { it.name }
}

private const val SKILL_REFERENCE = "Use skill://"

internal fun canInsertSkill(text: String, name: String, slash: Boolean): Boolean {
    val triggerLength = if (slash && text.startsWith('/')) 1 else 0
    return text.length - triggerLength <= MESSAGE_TEXT_LIMIT - SKILL_REFERENCE.length - name.length - 1
}

internal fun skillDraft(text: String, name: String, slash: Boolean): String? {
    if (!canInsertSkill(text, name, slash)) return null
    val request = if (slash) text.removePrefix("/") else text
    return "$SKILL_REFERENCE$name\n$request"
}

internal fun Skill.matches(query: String): Boolean = name.contains(query, ignoreCase = true) ||
    description?.contains(query, ignoreCase = true) == true

internal data class SkillHistory(val favorites: Set<String> = emptySet(), val recent: List<String> = emptyList()) {
    fun selected(name: String) = copy(recent = (listOf(name) + recent.filterNot { it == name }).take(5))
    fun favorite(name: String, value: Boolean) = copy(favorites = if (value) favorites + name else favorites - name)
    fun forCatalog(names: Set<String>) = SkillHistory(favorites.intersect(names), recent.filter { it in names })
}

internal fun decodeSkillHistory(raw: JsonElement?): SkillHistory {
    val obj = raw as? JsonObject ?: return SkillHistory()
    fun names(key: String) = (obj[key] as? JsonArray).orEmpty().mapNotNull { it.strictString()?.takeIf(::validSkillName) }
    return SkillHistory(names("favorites").toSet(), names("recent").distinct().take(5))
}

internal fun encodeSkillHistory(history: SkillHistory): JsonObject = buildJsonObject {
    put("favorites", JsonArray(history.favorites.map(::JsonPrimitive)))
    put("recent", JsonArray(history.recent.map(::JsonPrimitive)))
}
