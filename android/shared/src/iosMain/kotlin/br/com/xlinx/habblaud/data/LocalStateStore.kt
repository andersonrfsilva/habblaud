@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package br.com.xlinx.habblaud.data

import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import platform.Foundation.*
import platform.CoreCrypto.CC_SHA256

internal fun storageHash(value: String): String {
    val bytes = value.encodeToByteArray()
    val digest = UByteArray(32)
    bytes.usePinned { input -> digest.usePinned { output -> CC_SHA256(if (bytes.isEmpty()) null else input.addressOf(0), bytes.size.toUInt(), output.addressOf(0)) } }
    return digest.joinToString("") { it.toString(16).padStart(2, '0') }
}
private val runsOnMac: Boolean = NSProcessInfo.processInfo.let { it.macCatalystApp || it.iOSAppOnMac }
// No Mac o app segue em primeiro plano com a tela bloqueada (e volta do sleep antes do desbloqueio); com a classe
// Complete o disco do app fica ilegível nesse intervalo e tudo falha com "armazenamento seguro". Lá vale a classe
// até o primeiro desbloqueio (o FileVault cobre o disco); no iPad, que não roda bloqueado em primeiro plano, Complete.
internal val fileProtection: String? = if (runsOnMac) NSFileProtectionCompleteUntilFirstUserAuthentication else NSFileProtectionComplete
internal val writeProtection: NSDataWritingOptions =
    if (runsOnMac) NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication else NSDataWritingFileProtectionComplete
private var macProtectionMigrated = !runsOnMac
/**
 * Arquivos gravados no Mac antes da troca de classe passam à classe nova; com o disco ainda bloqueado, tenta na próxima.
 * Sem sandbox, a pasta pode ter arquivos de outros clientes (o Rust deixou settings.json e window.json): só os nomes
 * que este app grava. Avatares e downloads ficam de fora: o cache de avatares tolera falha e a pasta pode ser do usuário.
 */
private fun migrateMacProtection(directory: String) {
    if (macProtectionMigrated) return
    val files = NSFileManager.defaultManager
    val attributes = mapOf<Any?, Any?>(NSFileProtectionKey to fileProtection)
    val names = files.contentsOfDirectoryAtPath(directory, null).orEmpty().filterIsInstance<String>()
        .filter { it == "local_state.json" || it.startsWith("conversation-") || it.startsWith("sessions-") || it.startsWith("attachment-") }
    macProtectionMigrated = names.fold(true) { ok, name -> files.setAttributes(attributes, "$directory/$name", null) && ok }
}
internal val privateDirectory: String get() {
    val root = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
    val path = "$root/Zaplaud"
    check(NSFileManager.defaultManager.createDirectoryAtPath(path, true, mapOf(NSFileProtectionKey to fileProtection), null)) { "Could not create private storage" }
    migrateMacProtection(path)
    return path
}
internal fun protectedWrite(path: String, text: String) {
    val data = (text as NSString).dataUsingEncoding(NSUTF8StringEncoding)!!
    check(data.writeToFile(path, NSDataWritingAtomic or writeProtection, null)) { "Could not save private storage" }
}
internal fun privateRead(path: String): String? {
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return null
    return NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
        ?: error("Could not read private storage: $path")
}
internal fun removeOrphanAttachments(referencedUris: Set<String>) {
    val files = NSFileManager.defaultManager.contentsOfDirectoryAtPath(privateDirectory, null)
        ?: error("Could not list private attachments")
    files.filterIsInstance<String>().filter { it.startsWith("attachment-") }.forEach { name ->
        val path = "$privateDirectory/$name"
        if (NSURL.fileURLWithPath(path).absoluteString !in referencedUris) {
            check(NSFileManager.defaultManager.removeItemAtPath(path, null)) { "Could not remove orphan attachment" }
        }
    }
}
internal fun initializeAccountStorage() { StateDisk.ensureInitialized() }
private object StateDisk {
    val lock = Mutex()
    private val epochLock = NSRecursiveLock()
    fun <T> synchronizedEpoch(block: () -> T): T {
        epochLock.lock()
        try { return block() } finally { epochLock.unlock() }
    }
    val epochs = mutableMapOf<String, Long>()
    var sequence = 0L
    var sessionWritten = 0L
    val written = mutableMapOf<SessionKey, Long>()
    val settings = NSUserDefaults.standardUserDefaults
    val theme = MutableStateFlow(settings.stringForKey("theme") ?: "system")
    val fontScale = MutableStateFlow(settings.floatForKey("font_scale").takeIf { it in FONT_SCALES } ?: 1f)
    val summarize = MutableStateFlow(settings.boolForKey("summarize_replies"))
    val modelOrderByPrice = MutableStateFlow(settings.boolForKey("model_order_price"))
    val modelShortcuts = MutableStateFlow(MODEL_SHORTCUT_SLOTS.map { settings.stringForKey("model_shortcut_$it") })
    fun read(): MutableMap<String, JsonElement> = privateRead("$privateDirectory/local_state.json")?.let { wireJson.parseToJsonElement(it).jsonObject.toMutableMap() } ?: mutableMapOf()
    fun save(data: Map<String, JsonElement>) = protectedWrite("$privateDirectory/local_state.json", JsonObject(data).toString())
    init {
        val referenced = read().filterKeys { it.startsWith("message_") }.values
            .flatMap { messageDecode(it).draft.attachments }.mapTo(mutableSetOf()) { it.uri }
        removeOrphanAttachments(referenced)
    }
    fun ensureInitialized() = Unit
}
// Disco e JSON fora da thread principal; o mutex mantém exclusão e ordem de escrita.
private suspend fun <T> withDiskLock(block: () -> T): T = StateDisk.lock.withLock { withContext(Dispatchers.IO) { block() } }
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
            val files = NSFileManager.defaultManager.contentsOfDirectoryAtPath(privateDirectory, null) ?: error("Could not list private storage")
            files.filterIsInstance<String>().filter { it.startsWith("conversation-") }.forEach {
                check(NSFileManager.defaultManager.removeItemAtPath("$privateDirectory/$it", null)) { "Could not remove old account files" }
            }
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
    actual suspend fun retryUntil(origin: String): Long = (StateDisk.settings.objectForKey("retry_" + storageHash(origin)) as? NSNumber)?.longLongValue ?: 0
    actual suspend fun setRetryUntil(origin: String, until: Long) { StateDisk.settings.setObject(NSNumber(longLong = until), "retry_" + storageHash(origin)) }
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

    internal actual suspend fun updateSkillHistory(key: SkillAccount, epoch: Long, update: (SkillHistory) -> SkillHistory) =
        change { data ->
            if (key.origin !in origins(data) || conversationEpoch(key.origin) != epoch) return@change
            val name = skillHistoryKey(key)
            data[name] = encodeSkillHistory(update(decodeSkillHistory(data[name])))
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
            val files = NSFileManager.defaultManager.contentsOfDirectoryAtPath(privateDirectory, null) ?: error("Could not list private storage")
            files.filterIsInstance<String>().filter {
                (it.startsWith("conversation-") && it.endsWith(".json") && it.substringBeforeLast('-').endsWith("-$tag")) ||
                    (it.startsWith("sessions-") && it.endsWith("-$tag.json"))
            }.forEach {
                check(NSFileManager.defaultManager.removeItemAtPath("$privateDirectory/$it", null)) { "Could not remove old account files" }
            }
            removeOrphanAttachments(data.filterKeys { it.startsWith("message_") }.values.flatMap { messageDecode(it).draft.attachments }.mapTo(mutableSetOf()) { it.uri })
        }
    }
    actual suspend fun clear() = withContext(NonCancellable) {
        withDiskLock {
            val data = readState()
            val servers = origins(data)
            data.clear(); data["conversation_generation"] = JsonPrimitive(NSUUID().UUIDString)
            StateDisk.save(data)
            StateDisk.synchronizedEpoch {
                (StateDisk.epochs.keys.toSet() + servers).forEach { origin -> StateDisk.epochs[origin] = (StateDisk.epochs[origin] ?: 0L) + 1 }
            }
            StateDisk.written.clear()
            val files = NSFileManager.defaultManager.contentsOfDirectoryAtPath(privateDirectory, null) ?: error("Could not list private storage")
            files.filterIsInstance<String>().filter { it.startsWith("conversation-") || it.startsWith("sessions-") || it.startsWith("attachment-") }.forEach { check(NSFileManager.defaultManager.removeItemAtPath("$privateDirectory/$it", null)) { "Could not remove old account files" } }
        }
    }
    actual suspend fun notificationsEnabled(): Boolean = notificationPreference() == true
    actual suspend fun notificationPreference(): Boolean? =
        StateDisk.settings.objectForKey("notifications")?.let { StateDisk.settings.boolForKey("notifications") }
    actual suspend fun setNotificationsEnabled(enabled: Boolean) { StateDisk.settings.setBool(enabled, "notifications") }
    actual suspend fun deliverAs(): String = StateDisk.settings.stringForKey("deliver_as")?.takeIf { it in DELIVER_MODES } ?: "aside"
    actual suspend fun setDeliverAs(mode: String) { if (mode in DELIVER_MODES) StateDisk.settings.setObject(mode, "deliver_as") }
    actual suspend fun defaultView(): String = StateDisk.settings.stringForKey("view")?.takeIf { it in VIEWS } ?: "all"
    actual suspend fun setDefaultView(view: String) { if (view in VIEWS) StateDisk.settings.setObject(view, "view") }
    internal actual val modelShortcuts: Flow<List<String?>> = StateDisk.modelShortcuts
    internal actual suspend fun setModelShortcut(slot: Int, value: String?) {
        StateDisk.lock.withLock {
            val slots = StateDisk.modelShortcuts.value.toMutableList()
            slots[slot] = value
            val key = "model_shortcut_$slot"
            if (value == null) StateDisk.settings.removeObjectForKey(key) else StateDisk.settings.setObject(value, key)
            StateDisk.modelShortcuts.value = slots
        }
    }
    actual val theme: Flow<String> = StateDisk.theme
    actual suspend fun setTheme(theme: String) { if (theme in THEMES) { StateDisk.settings.setObject(theme, "theme"); StateDisk.theme.value = theme } }
    actual val fontScale: Flow<Float> = StateDisk.fontScale
    actual suspend fun stepFontScale(step: Int) {
        val scale = nextFontScale(StateDisk.fontScale.value, step)
        StateDisk.settings.setFloat(scale, "font_scale"); StateDisk.fontScale.value = scale
    }
    actual val summarize: Flow<Boolean> = StateDisk.summarize
    actual suspend fun setSummarize(on: Boolean) { StateDisk.settings.setBool(on, "summarize_replies"); StateDisk.summarize.value = on }
    actual val modelOrderByPrice: Flow<Boolean> = StateDisk.modelOrderByPrice
    actual suspend fun setModelOrderByPrice(on: Boolean) { StateDisk.settings.setBool(on, "model_order_price"); StateDisk.modelOrderByPrice.value = on }
    actual val notificationRules: Flow<NotificationRules> get() = iosNotificationRules
    actual suspend fun notifyEvents(): Pair<Boolean, Boolean> = iosNotificationRules.value.let { it.permission to it.done }
    actual suspend fun setNotifyEvents(permission: Boolean, done: Boolean) {
        StateDisk.settings.setBool(permission, "notify_permission")
        StateDisk.settings.setBool(done, "notify_done")
        iosNotificationRules.update { it.copy(permission = permission, done = done) }
    }
    actual suspend fun setNotifyMinTurn(enabled: Boolean) {
        StateDisk.settings.setBool(enabled, "notify_min_turn")
        iosNotificationRules.update { it.copy(minTurn = enabled) }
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

private val iosNotificationRules by lazy {
    fun enabled(key: String) = StateDisk.settings.objectForKey(key) == null || StateDisk.settings.boolForKey(key)
    MutableStateFlow(NotificationRules(enabled("notify_permission"), enabled("notify_done"), enabled("notify_min_turn")))
}
