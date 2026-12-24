package br.com.xlinx.habblaud.data

import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.*

internal data class Skill(
    val name: String, val description: String? = null, val command: Boolean = false, val completionText: String? = null,
) {
    val tag get() = if (completionText != null) "completion:$completionText" else if (command) "command:$name" else "skill:$name"
}
internal data class SkillAccount(val origin: String, val account: String) {
    constructor(key: SessionKey) : this(key.origin, key.account)
}

internal fun supportsSkills(provider: String?) = provider == "omp" || provider == "commandcode"

internal fun ReadingState.skillAgent(item: SessionItem): String? {
    if (connection != "connected" || !messagesAllowed || !messageGuard || item.sub ||
        !supportsSkills(item.key.provider) || selected?.key != item.key) return null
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

internal data class SlashCompletions(val items: List<Skill>, val hint: String?)

internal suspend fun HabblaudApi.completions(agent: String, session: SessionKey, slash: String): SlashCompletions {
    val response = request("/api/messages/completions", buildJsonObject {
        put("agentId", agent)
        put("expectedSessionId", session.sessionId)
        put("slash", slash)
    })
    return parseCompletions(response, session.sessionId, slash)
}

internal fun parseCompletions(body: String, sessionId: String, slash: String): SlashCompletions {
    require(body.length <= 180 * 1024 && body.encodeToByteArray().size <= 180 * 1024)
    val response = wireJson.parseToJsonElement(body).jsonObject
    require(response["sessionId"].strictString() == sessionId)
    val rows = response.getValue("items").jsonArray
    require(rows.size <= 100)
    val prefix = slash.substringBefore(' ') + " "
    fun JsonElement?.displayText() = strictString()?.takeIf {
        it.length <= 512 && it.isNotBlank() && it.none(::lineControl)
    }
    val items = rows.mapNotNull { entry ->
        val row = entry as? JsonObject ?: return@mapNotNull null
        val label = row["label"].displayText() ?: return@mapNotNull null
        val text = row["text"].strictString() ?: return@mapNotNull null
        if (!text.startsWith(prefix) || !validSlash(text) || text == slash) return@mapNotNull null
        Skill(label, row["description"].displayText(), command = true, completionText = text)
    }.distinctBy { it.completionText }
    return SlashCompletions(items, response["hint"].displayText())
}

internal fun parseSkills(body: String, expectedSessionId: String): List<Skill> {
    val response = wireJson.parseToJsonElement(body).jsonObject
    if (response["sessionId"].strictString() != expectedSessionId) throw ApiException(409, code = "session_changed")
    fun entries(rows: JsonArray, command: Boolean): List<Skill> {
        require(rows.size <= if (command) 512 else 256)
        return rows.map { entry ->
            val row = entry.jsonObject
            val name = requireNotNull(row["name"].strictString())
            require(if (command) validCommandName(name) else validSkillName(name))
            val description = row["description"].strictString()?.takeIf {
                it.length <= 256 && it.none(::lineControl)
            }
            Skill(name, description, command)
        }.distinctBy { it.name }
    }
    val skills = entries(response.getValue("skills").jsonArray, false)
    return skills + (response["commands"]?.let { entries(it.jsonArray, true) } ?: emptyList())
}

private fun lineControl(ch: Char) = ch.isISOControl() || ch == '\u2028' || ch == '\u2029'
private val forbiddenCommandChars = Regex("[\\p{Cc}\\p{Cf}\\p{Cs}\\u2028\\u2029]")
private fun validCommandName(name: String) = name.length in 1..160 &&
    name.none { it == '\\' || it.isWhitespace() } && !forbiddenCommandChars.containsMatchIn(name) &&
    name.split('/').none { it.isEmpty() || it in dotSegments }

internal fun slashName(body: String): String? {
    if (!body.startsWith('/')) return null
    var end = 1
    while (end < body.length && !body[end].isWhitespace() && !lineControl(body[end])) {
        if (end > 160) return null
        end++
    }
    return body.substring(1, end).takeIf(::validCommandName)
}

internal fun SkillDraft.insertCommand(token: SkillCommand, name: String): SkillDraft? {
    if (token.start != 0 || names.isNotEmpty()) return null
    val tail = body.drop(1 + token.query.length).trimStart(' ')
    if (name.length + 2 + tail.length > MESSAGE_TEXT_LIMIT) return null
    return copy(body = "/$name $tail")
}

internal fun validSlash(text: String) = text.length <= MESSAGE_TEXT_LIMIT && !forbiddenCommandChars.containsMatchIn(text)

internal fun List<Skill>.hasCommand(name: String?) = name != null && any { it.command && it.name == name }

internal fun List<Skill>.suggestions(query: String, history: SkillHistory, includeCommands: Boolean = true): List<Skill> {
    val matches = filter { (includeCommands || !it.command) && (query.isEmpty() || it.matches(query)) }
    if (query.isNotEmpty()) return matches.sortedBy { if (it.name == query) 0 else 1 }
    return matches.sortedBy {
        when {
            it.command -> 5
            it.name in history.favorites -> -1
            else -> history.recent.indexOf(it.name).let { index -> if (index < 0) 6 else index }
        }
    }
}

private const val SKILL_REFERENCE = "Use skill://"

internal data class SkillCommand(val start: Int, val query: String)

internal fun skillCommand(text: String, cursor: Int): SkillCommand? {
    if (cursor == 0 || text[cursor - 1].isWhitespace() || cursor < text.length && !text[cursor].isWhitespace()) return null
    var start = cursor - 1
    while (start > 0 && !text[start - 1].isWhitespace()) {
        if (cursor - start > 160) return null
        start--
    }
    if (text[start] != '/') return null
    val query = text.substring(start + 1, cursor)
    if (query.startsWith('.') || query.startsWith('~') || '/' in query || '\\' in query) return null
    return SkillCommand(start, query)
}

internal data class SkillDraft(val names: List<String>, val body: String) {
    fun encode(text: String = body): String = if (names.isEmpty()) text else buildString {
        for (name in names) append(SKILL_REFERENCE).append(name).append('\n')
        append(text)
    }

    fun fits(command: SkillCommand, name: String) = name in names ||
        names.sumOf { SKILL_REFERENCE.length + it.length + 1 } + body.length - command.query.length +
            SKILL_REFERENCE.length + name.length <= MESSAGE_TEXT_LIMIT

    fun choose(command: SkillCommand, name: String): SkillDraft? {
        if (!fits(command, name)) return null
        return SkillDraft(if (name in names) names else names + name,
            body.removeRange(command.start, command.start + command.query.length + 1))
    }
}

internal fun decodeSkillDraft(text: String): SkillDraft {
    if (!text.startsWith(SKILL_REFERENCE)) return SkillDraft(emptyList(), text)
    val names = linkedSetOf<String>()
    var start = 0
    while (text.startsWith(SKILL_REFERENCE, start)) {
        val end = text.indexOf('\n', start)
        if (end < 0) break
        val name = text.substring(start + SKILL_REFERENCE.length, end)
        if (!validSkillName(name)) break
        names.add(name)
        start = end + 1
    }
    return SkillDraft(names.toList(), text.substring(start))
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
