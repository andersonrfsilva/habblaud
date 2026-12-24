// Porta de iosMain/.../LocalStateStore.kt (mesmo formato em disco). Mudanças de regra valem nos dois.
package br.com.xlinx.habblaud.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock

internal fun storageHash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
internal val privateDirectory: String get() = dataDir.toString()
internal fun protectedWrite(path: String, text: String) {
    val target = Path.of(path)
    val temporary = Files.createTempFile(target.parent, ".zaplaud-", ".tmp")
    try {
        Files.writeString(temporary, text)
        Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary)
    }
}
internal fun privateRead(path: String): String? = Path.of(path).let { if (Files.exists(it)) Files.readString(it) else null }
internal fun initializeAccountStorage() { StateDisk.ensureInitialized() }
private object StateDisk {
    val lock = Mutex()
    private val epochLock = ReentrantLock()
    fun <T> synchronizedEpoch(block: () -> T): T {
        epochLock.lock()
        try { return block() } finally { epochLock.unlock() }
    }
    val epochs = mutableMapOf<String, Long>()
    var sequence = 0L
    var sessionWritten = 0L
    val written = mutableMapOf<SessionKey, Long>()
    val settings get() = settingsNode
    val theme = MutableStateFlow(settings.get("theme", null) ?: "system")
    val fontScale = MutableStateFlow(settings.getFloat("font_scale", 1f).takeIf { it in FONT_SCALES } ?: 1f)
    val summarize = MutableStateFlow(settings.getBoolean("summarize_replies", false))
    val modelOrderByPrice = MutableStateFlow(settings.getBoolean("model_order_price", false))
    val modelShortcuts = MutableStateFlow(MODEL_SHORTCUT_SLOTS.map { settings.get("model_shortcut_$it", null) })
    val notificationRules = MutableStateFlow(NotificationRules(
        settings.getBoolean("notify_permission", true),
        settings.getBoolean("notify_done", true),
        settings.getBoolean("notify_min_turn", true),
    ))
    fun read(): MutableMap<String, JsonElement> = privateRead("$privateDirectory/local_state.json")?.let { wireJson.parseToJsonElement(it).jsonObject.toMutableMap() } ?: mutableMapOf()
    fun save(data: Map<String, JsonElement>) = protectedWrite("$privateDirectory/local_state.json", JsonObject(data).toString())
    fun ensureInitialized() = Unit
}
private suspend fun <T> withDiskLock(block: () -> T): T = StateDisk.lock.withLock {
    withContext(Dispatchers.IO) { block() }
}
private fun Map<String, JsonElement>.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun messageDecode(value: JsonElement?): MessageLocalState {
    val o = value as? JsonObject ?: return MessageLocalState()
    fun operation(name: String): MessageOperation? = (o[name] as? JsonObject)?.let { MessageOperation(it.string("id"), it.string("status") ?: "unknown", (it["revision"] as? JsonPrimitive)?.longOrNull ?: 0, it.string("error")) }
    val attachments = (o["attachments"] as? JsonArray).orEmpty().mapNotNull { item -> runCatching { item.jsonObject.let { Attachment(it.string("uri")!!, it.string("name")!!, it.string("mime")!!, (it["size"] as? JsonPrimitive)?.longOrNull, (it["persistent"] as? JsonPrimitive)?.booleanOrNull == true) } }.getOrNull() }
    return MessageLocalState(MessageDraft(o.string("text") ?: "", (o["revision"] as? JsonPrimitive)?.longOrNull ?: 0, attachments), operation("operation"), operation("control"))
}
private fun messageEncode(state: MessageLocalState) = buildJsonObject {
    put("text", state.draft.text); put("revision", state.draft.revision)
    put("attachments", buildJsonArray { state.draft.attachments.forEach { a -> add(buildJsonObject { put("uri", a.uri); put("name", a.name); put("mime", a.mime); put("size", a.size?.let(::JsonPrimitive) ?: JsonNull); put("persistent", a.persistent) }) } })
    fun op(name: String, value: MessageOperation?) { value?.let { put(name, buildJsonObject { put("id", it.id?.let(::JsonPrimitive) ?: JsonNull); put("status", it.status); put("revision", it.revision); it.error?.let { error -> put("error", error) } }) } }
    op("operation", state.operation); op("control", state.control)
}
actual class LocalStateStore actual constructor() : MessageStore {
    private fun tag(origin: String) = storageHash(origin).take(16)
    private fun origins(data: Map<String, JsonElement>): List<String> =
        (data["servers"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    private fun readState(): MutableMap<String, JsonElement> {
        val data = StateDisk.read()
        val legacyOrigin = data.string("origin")
        if ("servers" !in data && legacyOrigin != null) {
            val tag = tag(legacyOrigin)
            data["servers"] = JsonArray(listOf(JsonPrimitive(legacyOrigin)))
            for (prefix in listOf("message_", "view_", "deliver_")) {
                data.keys.filter { it.startsWith(prefix) && it.removePrefix(prefix).matches(Regex("[0-9a-f]{64}")) }.forEach { key ->
                    data[prefix + tag + "_" + key.removePrefix(prefix)] = data.remove(key)!!
                }
            }
            data.remove("seen_replies")?.let { data["seen_replies_$tag"] = it }
            data.remove("origin")
            StateDisk.save(data)
            Files.list(dataDir).use { files -> files.filter { it.fileName.toString().startsWith("conversation-") }.forEach { Files.delete(it) } }
        }
        return data
    }
    private suspend fun <T> read(block: (MutableMap<String, JsonElement>) -> T): T = withDiskLock { block(readState()) }
    private suspend fun change(block: (MutableMap<String, JsonElement>) -> Unit) = withDiskLock { val data = readState(); block(data); StateDisk.save(data) }
    private fun hash(prefix: String, key: SessionKey) = prefix + tag(key.origin) + "_" + storageHash(key.serialize())
    actual suspend fun usesAttachment(uri: String): Boolean = read { data -> data.filterKeys { it.startsWith("message_") }.values.any { messageDecode(it).draft.attachments.any { a -> a.uri == uri } } }
    actual override suspend fun message(key: SessionKey): MessageLocalState = read { messageDecode(it[hash("message_", key)]) }
    actual override suspend fun updateMessage(key: SessionKey, update: (MessageLocalState) -> MessageLocalState): MessageLocalState {
        var result = MessageLocalState()
        change { check(key.origin in origins(it)) { "Connection changed" }; result = update(messageDecode(it[hash("message_", key)])); it[hash("message_", key)] = messageEncode(result) }
        return result
    }
    actual suspend fun lastSession(): SessionKey? = read { it.string("last_session")?.let { value -> runCatching { SessionKey.deserialize(value) }.getOrNull() } }
    actual suspend fun setLastSession(key: SessionKey?) = change { if (key == null) it.remove("last_session") else it["last_session"] = JsonPrimitive(key.serialize()) }
    internal actual suspend fun setLastSession(key: SessionKey?, write: ConversationWrite) = withDiskLock {
        val data = readState()
        if (write.epoch != conversationEpoch(write.origin) || write.origin !in origins(data) || (key != null && key.origin != write.origin) || write.sequence <= StateDisk.sessionWritten) return@withDiskLock
        if (key == null) data.remove("last_session") else data["last_session"] = JsonPrimitive(key.serialize())
        StateDisk.save(data); StateDisk.sessionWritten = write.sequence
    }
    internal actual fun conversationEpoch(origin: String): Long = StateDisk.synchronizedEpoch { StateDisk.epochs.getOrPut(origin) { 0L } }
    internal actual fun conversationWrite(origin: String, epoch: Long): ConversationWrite = StateDisk.synchronizedEpoch { ConversationWrite(origin, epoch, ++StateDisk.sequence) }
    private fun conversationPath(key: SessionKey, data: Map<String, JsonElement>) = "$privateDirectory/conversation-${data.string("conversation_generation")}-${tag(key.origin)}-${storageHash(key.serialize())}.json"
    private fun sessionsPath(origin: String, data: Map<String, JsonElement>) = "$privateDirectory/sessions-${data.string("conversation_generation")}-${tag(origin)}.json"
    actual suspend fun cachedSessions(origin: String): List<SessionItem> = read { data ->
        if (origin !in origins(data)) emptyList()
        else runCatching { privateRead(sessionsPath(origin, data))?.let { decodeCachedSessions(origin, it) } }
            .getOrNull().orEmpty()
    }
    actual suspend fun setCachedSessions(origin: String, sessions: List<SessionItem>) = withDiskLock {
        val data = readState()
        if (origin !in origins(data)) return@withDiskLock
        val prefix = "marks_${tag(origin)}_"
        val marks = data.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }.mapValues { decodeSessionMarks(it.value) }
        runCatching { protectedWrite(sessionsPath(origin, data), encodeCachedSessions(origin, sessions, marks, ::seenId)) }
        Unit
    }
    actual suspend fun conversation(key: SessionKey): CachedConversation? = read { if (key.origin !in origins(it)) null else privateRead(conversationPath(key, it))?.let { text -> runCatching { decodeConversation(text) }.getOrNull() } }
    internal actual var beforeConversationWrite: suspend () -> Unit = {}
    internal actual var afterConversationWrite: () -> Unit = {}
    internal actual suspend fun setConversation(key: SessionKey, entries: List<TerminalEntry>, truncated: Boolean, write: ConversationWrite, summaries: Map<String, String>, reading: ConversationReading) {
        try { beforeConversationWrite(); withDiskLock {
            val data = readState()
            if (write.origin != key.origin || write.epoch != conversationEpoch(key.origin) || key.origin !in origins(data) || write.sequence <= (StateDisk.written[key] ?: 0)) return@withDiskLock
            protectedWrite(conversationPath(key, data), encodeConversation(entries, truncated, summaries, reading)); StateDisk.written[key] = write.sequence
        } } finally { afterConversationWrite() }
    }
    actual suspend fun retryUntil(origin: String): Long = StateDisk.settings.getLong("retry_" + storageHash(origin), 0)
    actual suspend fun setRetryUntil(origin: String, until: Long) = withDiskLock { StateDisk.settings.putLong("retry_" + storageHash(origin), until); StateDisk.settings.flush() }
    actual suspend fun servers(): List<String> = read { origins(it) }
    actual suspend fun addServer(origin: String) = withContext(NonCancellable) {
        withDiskLock {
            val data = readState()
            val servers = origins(data)
            if (origin !in servers) {
                data["servers"] = JsonArray((servers + origin).map(::JsonPrimitive))
                StateDisk.save(data)
            }
        }
    }
    private fun skillHistoryKey(key: SkillAccount) = "skills_${tag(key.origin)}_${tag(key.account)}"
    internal actual suspend fun skillHistory(key: SkillAccount): SkillHistory =
        read { decodeSkillHistory(it[skillHistoryKey(key)]) }
    internal actual suspend fun updateSkillHistory(key: SkillAccount, epoch: Long, update: (SkillHistory) -> SkillHistory) {
        withDiskLock {
            val data = readState()
            if (key.origin !in origins(data) || epoch != conversationEpoch(key.origin)) return@withDiskLock
            val name = skillHistoryKey(key)
            data[name] = encodeSkillHistory(update(decodeSkillHistory(data[name])))
            StateDisk.save(data)
        }
    }
    actual suspend fun removeServer(origin: String) = withContext(NonCancellable) {
        withDiskLock {
            val data = readState()
            val tag = tag(origin)
            data["servers"] = JsonArray(origins(data).filterNot { it == origin }.map(::JsonPrimitive))
            data.keys.filter { key -> listOf("message_", "view_", "deliver_", "marks_", "skills_").any { key.startsWith("${it}${tag}_") } || key == "seen_replies_$tag" }.forEach { data.remove(it) }
            val last = data.string("last_session")?.let { runCatching { SessionKey.deserialize(it) }.getOrNull() }
            if (last?.origin == origin) data.remove("last_session")
            StateDisk.save(data)
            StateDisk.synchronizedEpoch { StateDisk.epochs[origin] = (StateDisk.epochs[origin] ?: 0L) + 1 }
            StateDisk.written.keys.filter { it.origin == origin }.forEach { StateDisk.written.remove(it) }
            Files.list(dataDir).use { files -> files.filter {
                val name = it.fileName.toString()
                (name.startsWith("conversation-") && name.endsWith(".json") && name.substringBeforeLast('-').endsWith("-$tag")) ||
                    (name.startsWith("sessions-") && name.endsWith("-$tag.json"))
            }.forEach { Files.delete(it) } }
        }
    }
    actual suspend fun clear() = withContext(NonCancellable) {
        withDiskLock {
            val data = readState()
            val servers = origins(data)
            data.clear(); data["conversation_generation"] = JsonPrimitive(UUID.randomUUID().toString())
            StateDisk.save(data)
            StateDisk.synchronizedEpoch {
                (StateDisk.epochs.keys.toSet() + servers).forEach { origin -> StateDisk.epochs[origin] = (StateDisk.epochs[origin] ?: 0L) + 1 }
            }
            StateDisk.written.clear()
            Files.list(dataDir).use { files -> files.filter { it.fileName.toString().startsWith("conversation-") || it.fileName.toString().startsWith("sessions-") || it.fileName.toString().startsWith("attachment-") }.forEach { Files.delete(it) } }
        }
    }
    actual suspend fun notificationsEnabled(): Boolean = notificationPreference() == true
    actual suspend fun notificationPreference(): Boolean? = StateDisk.settings.get("notifications", null)?.toBooleanStrictOrNull()
    actual suspend fun setNotificationsEnabled(enabled: Boolean) = withDiskLock { StateDisk.settings.putBoolean("notifications", enabled); StateDisk.settings.flush() }
    actual suspend fun deliverAs(): String = StateDisk.settings.get("deliver_as", null)?.takeIf { it in DELIVER_MODES } ?: "aside"
    actual suspend fun setDeliverAs(mode: String): Unit = withDiskLock { if (mode in DELIVER_MODES) { StateDisk.settings.put("deliver_as", mode); StateDisk.settings.flush() } }
    actual suspend fun defaultView(): String = StateDisk.settings.get("view", null)?.takeIf { it in VIEWS } ?: "all"
    actual suspend fun setDefaultView(view: String): Unit = withDiskLock { if (view in VIEWS) { StateDisk.settings.put("view", view); StateDisk.settings.flush() } }
    actual val theme: Flow<String> = StateDisk.theme
    actual suspend fun setTheme(theme: String): Unit = withDiskLock { if (theme in THEMES) { StateDisk.settings.put("theme", theme); StateDisk.settings.flush(); StateDisk.theme.value = theme } }
    actual val fontScale: Flow<Float> = StateDisk.fontScale
    actual suspend fun stepFontScale(step: Int): Unit = withDiskLock {
        val scale = nextFontScale(StateDisk.fontScale.value, step)
        StateDisk.settings.putFloat("font_scale", scale); StateDisk.settings.flush(); StateDisk.fontScale.value = scale
    }
    actual val summarize: Flow<Boolean> = StateDisk.summarize
    actual suspend fun setSummarize(on: Boolean) = withDiskLock { StateDisk.settings.putBoolean("summarize_replies", on); StateDisk.settings.flush(); StateDisk.summarize.value = on }
    internal actual val modelShortcuts: Flow<List<String?>> = StateDisk.modelShortcuts
    internal actual suspend fun setModelShortcut(slot: Int, value: String?) {
        withDiskLock {
            val slots = StateDisk.modelShortcuts.value.toMutableList()
            slots[slot] = value
            val key = "model_shortcut_$slot"
            if (value == null) StateDisk.settings.remove(key) else StateDisk.settings.put(key, value)
            StateDisk.settings.flush()
            StateDisk.modelShortcuts.value = slots
        }
    }
    actual val modelOrderByPrice: Flow<Boolean> = StateDisk.modelOrderByPrice
    actual suspend fun setModelOrderByPrice(on: Boolean) = withDiskLock {
        StateDisk.settings.putBoolean("model_order_price", on)
        StateDisk.settings.flush()
        StateDisk.modelOrderByPrice.value = on
    }
    actual val notificationRules: Flow<NotificationRules> = StateDisk.notificationRules
    actual suspend fun notifyEvents(): Pair<Boolean, Boolean> = StateDisk.notificationRules.value.let { it.permission to it.done }
    actual suspend fun setNotifyEvents(permission: Boolean, done: Boolean) {
        withDiskLock {
            StateDisk.settings.putBoolean("notify_permission", permission)
            StateDisk.settings.putBoolean("notify_done", done)
            StateDisk.settings.flush()
            StateDisk.notificationRules.value = StateDisk.notificationRules.value.copy(permission = permission, done = done)
        }
    }
    actual suspend fun setNotifyMinTurn(enabled: Boolean) {
        withDiskLock {
            StateDisk.settings.putBoolean("notify_min_turn", enabled)
            StateDisk.settings.flush()
            StateDisk.notificationRules.value = StateDisk.notificationRules.value.copy(minTurn = enabled)
        }
    }
    actual suspend fun sessionView(key: SessionKey): String = read { it.string(hash("view_", key)) }?.takeIf { it in VIEWS } ?: defaultView()
    actual suspend fun setSessionView(key: SessionKey, view: String) { if (view in VIEWS) change { check(key.origin in origins(it)) { "Connection changed" }; it[hash("view_", key)] = JsonPrimitive(view) } }
    actual suspend fun sessionDeliverAs(key: SessionKey): String = read { it.string(hash("deliver_", key)) }?.takeIf { it in DELIVER_MODES } ?: deliverAs()
    actual suspend fun setSessionDeliverAs(key: SessionKey, mode: String) { if (mode in DELIVER_MODES) change { check(key.origin in origins(it)) { "Connection changed" }; it[hash("deliver_", key)] = JsonPrimitive(mode) } }
    actual suspend fun sessionMarks(origin: String): Map<String, SessionMarks> = read { data ->
        val prefix = "marks_${tag(origin)}_"
        data.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }.mapValues { decodeSessionMarks(it.value) }
    }
    actual suspend fun setSessionMarks(key: SessionKey, marks: SessionMarks) = change {
        check(key.origin in origins(it)) { "Connection changed" }
        val name = hash("marks_", key)
        if (marks == SessionMarks()) it.remove(name) else it[name] = encodeSessionMarks(marks)
    }
    actual fun seenId(key: SessionKey): String = storageHash(key.serialize())
    actual suspend fun seenReplies(origin: String): Map<String, Long> = read { (it["seen_replies_${tag(origin)}"] as? JsonObject)?.mapNotNull { (key, value) -> (value as? JsonPrimitive)?.longOrNull?.let { key to it } }?.toMap().orEmpty() }
    actual suspend fun setSeenReplies(origin: String, seen: Map<String, Long>) = change {
        check(origin in origins(it)) { "Connection changed" }
        it["seen_replies_${tag(origin)}"] = JsonObject(seen.mapValues { JsonPrimitive(it.value) })
    }
    internal actual suspend fun setSeenReplies(origin: String, seen: Map<String, Long>, epoch: Long) = withDiskLock {
        val data = readState()
        if (epoch != conversationEpoch(origin) || origin !in origins(data)) return@withDiskLock
        data["seen_replies_${tag(origin)}"] = JsonObject(seen.mapValues { JsonPrimitive(it.value) })
        StateDisk.save(data)
    }
}
