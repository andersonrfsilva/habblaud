package br.com.xlinx.habblaud.data

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.*

internal data class ConversationWrite(val origin: String, val epoch: Long, val sequence: Long)

data class MessageDraft(val text: String = "", val revision: Long = 0, val attachments: List<Attachment> = emptyList())
data class MessageOperation(val id: String? = null, val status: String = "unknown", val revision: Long = 0, val error: String? = null)
data class MessageLocalState(val draft: MessageDraft = MessageDraft(), val operation: MessageOperation? = null, val control: MessageOperation? = null)

data class SessionMarks(val pinned: Boolean = false, val favorite: Boolean = false)

internal fun decodeSessionMarks(value: JsonElement?): SessionMarks {
    val objectValue = value as? JsonObject ?: return SessionMarks()
    return SessionMarks(
        (objectValue["pinned"] as? JsonPrimitive)?.booleanOrNull == true,
        (objectValue["favorite"] as? JsonPrimitive)?.booleanOrNull == true,
    )
}

internal fun encodeSessionMarks(marks: SessionMarks): JsonObject = buildJsonObject {
    put("pinned", marks.pinned)
    put("favorite", marks.favorite)
}
interface MessageStore {
    suspend fun message(key: SessionKey): MessageLocalState
    suspend fun updateMessage(key: SessionKey, update: (MessageLocalState) -> MessageLocalState): MessageLocalState
}

val DELIVER_MODES = listOf("aside", "followUp", "steer")
val VIEWS = listOf("all", "prompts", "no_tools")
val THEMES = listOf("system", "light", "dark")
val FONT_SCALES = listOf(0.8f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f)
/** Próximo tamanho da fonte da interface: passo 0 volta ao normal; nos extremos fica onde está. */
fun nextFontScale(current: Float, step: Int): Float {
    if (step == 0) return 1f
    val at = FONT_SCALES.indexOfFirst { it >= current - 0.001f }.takeIf { it >= 0 } ?: FONT_SCALES.lastIndex
    return FONT_SCALES[(at + step).coerceIn(FONT_SCALES.indices)]
}
internal val MODEL_SHORTCUT_SLOTS = 0 until 5


data class ReadingPosition(val entryId: String? = null, val offset: Int = 0, val following: Boolean = true)
data class ConversationReading(val expanded: Set<String> = emptySet(), val position: ReadingPosition = ReadingPosition()) {
    fun expand(id: String, open: Boolean): ConversationReading =
        copy(expanded = (expanded - id).let { if (open) (it + id).toList().takeLast(500).toSet() else it })
}

/** O índice é resolvido só depois de carregar a conversa; entradas novas não mudam a âncora. */
internal fun readingIndex(ids: List<String>, position: ReadingPosition): Int? =
    if (position.following) 0.takeIf { ids.isNotEmpty() }
    else ids.indexOf(position.entryId).takeIf { it >= 0 }

data class CachedConversation(val entries: List<TerminalEntry>, val truncated: Boolean, val summaries: Map<String, String> = emptyMap(), val reading: ConversationReading = ConversationReading())

/** Chave do resumo de uma entrada: o id e o texto (uma entrada reescrita pede outro resumo). */
internal fun summaryKey(entry: TerminalEntry): String = "${entry.id}:${entry.text.hashCode()}"

/**
 * Guarda as últimas 500 entradas (a janela do `init` do servidor): o arquivo não cresce sem limite. Os resumos vão
 * junto, só os das entradas que ficaram.
 */
internal fun encodeConversation(entries: List<TerminalEntry>, truncated: Boolean, summaries: Map<String, String> = emptyMap(), reading: ConversationReading = ConversationReading()): String = buildJsonObject {
    val kept = entries.takeLast(500)
    put("truncated", truncated || entries.size > 500)
    put("entries", buildJsonArray {
        kept.forEach { e ->
            add(buildJsonObject {
                put("id", e.id); put("kind", e.kind); put("text", e.text)
                e.title?.let { put("title", it) }; e.toolUseId?.let { put("toolUseId", it) }
                if (e.truncated) put("truncated", true); e.at?.let { put("at", it) }
            })
        }
    })
    if (summaries.isNotEmpty()) put("summaries", buildJsonObject {
        kept.forEach { e -> val key = summaryKey(e); summaries[key]?.let { put(key, it) } }
    })
    put("expanded", buildJsonArray { reading.expanded.toList().takeLast(500).forEach { add(it) } })
    put("position", buildJsonObject {
        reading.position.entryId?.let { put("entryId", it) }
        put("offset", reading.position.offset)
        put("following", reading.position.following)
    })
}.toString()

internal fun decodeConversation(text: String): CachedConversation {
    val root = wireJson.parseToJsonElement(text).jsonObject
    val summaries = (root["summaries"] as? JsonObject)?.mapNotNull { (key, value) -> (value as? JsonPrimitive)?.takeIf { it.isString }?.let { key to it.content } }?.toMap().orEmpty()
    val expanded = (root["expanded"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { it.isString }?.content }.takeLast(500).toSet()
    val position = root["position"] as? JsonObject
    val anchor = ReadingPosition(
        (position?.get("entryId") as? JsonPrimitive)?.contentOrNull,
        ((position?.get("offset") as? JsonPrimitive)?.intOrNull ?: 0).coerceAtLeast(0),
        (position?.get("following") as? JsonPrimitive)?.booleanOrNull ?: true,
    )
    return CachedConversation(root.objects("entries").mapNotNull(TerminalEntry::parse), root.flag("truncated"), summaries, ConversationReading(expanded, anchor))
}

expect class LocalStateStore() : MessageStore {
    suspend fun usesAttachment(uri: String): Boolean
    override suspend fun message(key: SessionKey): MessageLocalState
    override suspend fun updateMessage(key: SessionKey, update: (MessageLocalState) -> MessageLocalState): MessageLocalState
    suspend fun lastSession(): SessionKey?
    suspend fun setLastSession(key: SessionKey?)
    internal suspend fun setLastSession(key: SessionKey?, write: ConversationWrite)
    internal fun conversationEpoch(origin: String): Long
    internal fun conversationWrite(origin: String, epoch: Long): ConversationWrite
    suspend fun conversation(key: SessionKey): CachedConversation?
    internal var beforeConversationWrite: suspend () -> Unit
    internal var afterConversationWrite: () -> Unit
    internal suspend fun setConversation(key: SessionKey, entries: List<TerminalEntry>, truncated: Boolean, write: ConversationWrite, summaries: Map<String, String> = emptyMap(), reading: ConversationReading = ConversationReading())
    suspend fun retryUntil(origin: String): Long
    suspend fun setRetryUntil(origin: String, until: Long)
    suspend fun servers(): List<String>
    suspend fun addServer(origin: String)
    suspend fun removeServer(origin: String)
    internal suspend fun skillHistory(key: SkillAccount): SkillHistory
    internal suspend fun updateSkillHistory(key: SkillAccount, epoch: Long, update: (SkillHistory) -> SkillHistory)
    suspend fun notificationsEnabled(): Boolean
    suspend fun notificationPreference(): Boolean?
    suspend fun setNotificationsEnabled(enabled: Boolean)
    suspend fun deliverAs(): String
    suspend fun setDeliverAs(mode: String)
    suspend fun defaultView(): String
    suspend fun setDefaultView(view: String)
    val theme: Flow<String>
    suspend fun setTheme(theme: String)
    /** Multiplica o tamanho de todo texto da interface (Ctrl/Cmd + e −). */
    val fontScale: Flow<Float>
    /** Aplica [nextFontScale] sobre o valor salvo, na mesma escrita. */
    suspend fun stepFontScale(step: Int)
    val summarize: Flow<Boolean>
    suspend fun setSummarize(on: Boolean)
    /** Seletor de modelos em ordem de preço (senão, por provedor). */
    val modelOrderByPrice: Flow<Boolean>
    suspend fun setModelOrderByPrice(on: Boolean)
    internal val modelShortcuts: Flow<List<String?>>
    internal suspend fun setModelShortcut(slot: Int, value: String?)
    suspend fun notifyEvents(): Pair<Boolean, Boolean>
    suspend fun setNotifyEvents(permission: Boolean, done: Boolean)
    val notificationRules: Flow<NotificationRules>
    suspend fun setNotifyMinTurn(enabled: Boolean)
    suspend fun sessionView(key: SessionKey): String
    suspend fun setSessionView(key: SessionKey, view: String)
    suspend fun sessionDeliverAs(key: SessionKey): String
    suspend fun setSessionDeliverAs(key: SessionKey, mode: String)
    suspend fun sessionMarks(origin: String): Map<String, SessionMarks>
    suspend fun setSessionMarks(key: SessionKey, marks: SessionMarks)
    fun seenId(key: SessionKey): String
    suspend fun seenReplies(origin: String): Map<String, Long>
    suspend fun setSeenReplies(origin: String, seen: Map<String, Long>)
    internal suspend fun setSeenReplies(origin: String, seen: Map<String, Long>, epoch: Long)
    suspend fun clear()
}
