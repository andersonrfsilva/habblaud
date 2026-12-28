package br.com.xlinx.habblaud.data

import io.ktor.util.date.getTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.add
import br.com.xlinx.habblaud.data.AttachmentBody
import kotlin.random.Random

private val HEX_CHARS = "0123456789abcdef"

/** Gera um identificador aleatório compatível com `/^[A-Za-z0-9_-]{1,64}$/` (32 chars hex = 128 bits). */
internal fun newClientRequestId(): String {
    val bytes = Random.nextBytes(16)
    return buildString(32) {
        for (b in bytes) {
            val v = b.toInt() and 0xff
            append(HEX_CHARS[v ushr 4])
            append(HEX_CHARS[v and 0x0f])
        }
    }
}

internal fun supportsSessionControl(provider: String?) = provider == "omp" || provider == "zeroclaw" || provider == "commandcode"
/** A caixa de texto completa: gestos no clipe e no Enviar e comandos `/`. */
internal fun composerTools(provider: String?) = provider == "omp" || provider == "commandcode"
/** «Documentar para encerrar» é uma mensagem comum que pede a skill. */
internal fun supportsDocumentClose(provider: String?) = provider == "omp" || provider == "commandcode"

/** `/new` pela API: o Command Code não abre conversa nova pela API de mods. */
internal fun supportsNewSession(provider: String?) = provider == "omp" || provider == "zeroclaw"
/** Controles do menu da sessão (POST /api/messages/control) que cada provedor aceita. */
internal fun controlKinds(provider: String?): Set<String> = when (provider) {
    "omp" -> setOf("model", "thinking", "shake")
    "commandcode" -> setOf("model", "thinking", "compact")
    else -> emptySet()
}
internal fun messageDelivery(provider: String?, preference: String, asideDelivery: Boolean = false): String? = when (provider) {
    "omp" -> preference
    "commandcode" -> if (asideDelivery) preference else if (preference == "steer") "steer" else "followUp"
    "zeroclaw" -> if (preference == "steer") "steer" else "followUp"
    else -> null
}

private const val DOCUMENT_CLOSE_REVISION = -1L
private const val DOCUMENT_CLOSE_TEXT = "Documente o que fizemos nesta sessão seguindo skill://documentar-para-encerrar. Mantenha a sessão aberta para eu encerrar manualmente."
internal const val MESSAGE_TEXT_LIMIT = 20000

/** Motivo de recusa do servidor, pronto para a tela. */
internal fun errorReason(text: String?): String? = text?.trim()?.take(300)?.ifEmpty { null }
private fun ApiException.refusal(): String? = if (status in 400..499) errorReason(detail) else null

private fun agentBusy(status: String?) = status in setOf("working", "waiting", "shell", "busy")
/** Mensagem confirmada com o agente ocupado; `seen` são entradas iguais que já estavam na conversa no envio. */
private data class QueuedMessage(val text: String, val seen: Set<String>) {
    fun matches(entry: TerminalEntry) = entry.kind == "user" && entry.id !in seen && entry.text.trim() == text.trim()
}
private data class Observed(val key: SessionKey, val status: String?, val entries: List<TerminalEntry>)

internal fun JsonObjectBuilder.modelControlFields(model: String, thinking: String?) {
    put("model", model)
    thinking?.let { put("thinking", it) }
}

/** O aviso de parada vale só para o turno em que ela foi pedida. */
internal fun ComposerState.stopPending(item: SessionItem) =
    stopAcknowledged && item.status == "working" && item.statusSince.let { since -> since == null || (control?.revision ?: 0) >= since }

/** Fila da sessão: a do servidor, quando ele a informa; senão a deduzida pelo app. */
internal fun ComposerState.queueTexts(item: SessionItem): List<String> = item.queuedMessages?.map { it.text } ?: queued

/** A mensagem já está na fila do servidor: a confirmação do envio não se repete ao lado dela. */
internal fun MessageOperation.shownInQueue(item: SessionItem) = status != "failed" && item.queuedMessages?.any { it.id == id } == true

internal val ComposerState.controlPending: Boolean
    get() = commandResult?.status == "pending" || control?.status == "queued" || control?.status == "sent"

/** Comando omp pelo menu (shake, modelo, raciocínio): `kind` diz qual, `status` vai de pending a sent/failed/unknown. */
data class CommandResult(val kind: String, val status: String, val error: String? = null)
data class ComposerState(val key: SessionKey? = null, val draft: MessageDraft = MessageDraft(), val operation: MessageOperation? = null, val control: MessageOperation? = null, val controlError: String? = null, val loading: Boolean = false, val sending: Boolean = false, val error: String? = null, val progress: String? = null, val unavailable: Set<String> = emptySet(), val commandResult: CommandResult? = null, val errorDetail: String? = null,
    /** Parada do Command Code confirmada, com o agente ainda em "working". */
    val stopAcknowledged: Boolean = false,
    val queued: List<String> = emptyList(),
) {
    val needsResendConfirmation: Boolean
        get() = operation?.status == "unknown" && operation.revision == draft.revision
    val showUnknownOperation: Boolean
        get() = needsResendConfirmation || (operation?.status == "unknown" && operation.revision == DOCUMENT_CLOSE_REVISION)
}

class MessageController(
    private val request: suspend (String, String?) -> String,
    private val store: MessageStore,
    private val scope: CoroutineScope,
    private val eligible: (SessionKey, String) -> Boolean,
    private val changed: () -> Unit,
    private val unauthorized: () -> Unit,
    private val attachments: Attachments? = null,
    private val upload: (suspend (String, String, AttachmentBody) -> String)? = null,
    private val inUse: suspend (String) -> Boolean = { false },
    private val attachmentBody: ((Attachment, (Long) -> Unit) -> AttachmentBody)? = null,
    private val idempotencySupported: () -> Boolean = { false },
    private val asideDelivery: (SessionKey) -> Boolean = { false },
) {
    constructor(api: HabblaudApi, store: LocalStateStore, scope: CoroutineScope, eligible: (SessionKey, String) -> Boolean, changed: () -> Unit, unauthorized: () -> Unit, idempotencySupported: () -> Boolean = { false }, asideDelivery: (SessionKey) -> Boolean = { false }) :
        this({ path, body -> api.request(path, body?.let { wireJson.parseToJsonElement(it).jsonObject }) }, store, scope, eligible, changed, unauthorized, api.attachments, api::upload, store::usesAttachment, idempotencySupported = idempotencySupported, asideDelivery = asideDelivery)

    private val mutable = MutableStateFlow(ComposerState())
    val state: StateFlow<ComposerState> = mutable
    /** Modo de entrega no omp: aside (acrescenta agora), followUp (enfileira) ou steer (muda a direção). */
    var deliverAs = "aside"
    private val drafts = mutableMapOf<SessionKey, MessageDraft>()
    private val sending = mutableSetOf<SessionKey>()
    private val requestIds = mutableMapOf<Pair<SessionKey, Long>, String>()
    private var poll: Job? = null
    private var controlPoll: Job? = null
    private var observed: Observed? = null
    private val awaitingDelivery = mutableMapOf<String, QueuedMessage>()
    private val queued = mutableMapOf<SessionKey, List<QueuedMessage>>()
    private val controlling = mutableSetOf<SessionKey>()
    private var visible = false
    private var generation = 0
    private val uploadJobs = mutableMapOf<SessionKey, Job>()
    private val commandJobs = mutableSetOf<Job>()
    private fun trackCommand(job: Job) {
        commandJobs.add(job)
        job.invokeOnCompletion { commandJobs.remove(job) }
    }
    private val activeUploads = mutableMapOf<String, Int>()
    private val pendingRelease = mutableSetOf<Attachment>()
    private val transientUris = mutableSetOf<String>()

    private suspend fun releaseUnused(items: List<Attachment>) {
        items.forEach { item ->
            if ((activeUploads[item.uri] ?: 0) > 0) pendingRelease.add(item)
            else if (!inUse(item.uri)) withContext(Dispatchers.IO) { attachments?.release(item) }
        }
    }

    fun start() { if (visible) return; visible = true; state.value.key?.let { open(it) } }
    fun stop() {
        visible = false
        poll?.cancel(); controlPoll?.cancel(); poll = null; controlPoll = null
        uploadJobs.values.toList().forEach { it.cancel() }
        commandJobs.toList().forEach { it.cancel() }
        if (state.value.commandResult?.status == "pending") {
            mutable.value = state.value.copy(commandResult = state.value.commandResult?.copy(status = "unknown"))
        }
    }
    /**
     * Publica o rascunho que [saved] deixou no disco, a menos que o usuário tenha editado durante a gravação: aí fica o
     * editado. A limpeza após o envio e a edição empatam na revisão; o mantido sobe a dele para vencer no disco.
     */
    private suspend fun settleDraft(key: SessionKey, saved: MessageDraft): MessageDraft {
        val edited = drafts[key]?.takeIf { it.revision >= saved.revision && it != saved }
        val draft = edited?.copy(revision = maxOf(edited.revision, saved.revision + 1)) ?: saved
        drafts[key] = draft
        // Junto do mapa, antes de suspender: a próxima edição parte da revisão publicada.
        if (state.value.key == key) mutable.value = state.value.copy(draft = draft)
        if (edited != null) withContext(NonCancellable) {
            store.updateMessage(key) { if (it.draft.revision < draft.revision) it.copy(draft = draft) else it }
        }
        return drafts.getValue(key)
    }
    fun open(key: SessionKey) {
        generation++
        val token = generation
        poll?.cancel()
        controlPoll?.cancel()
        mutable.value = if (mutable.value.key == key && drafts.containsKey(key)) {
            mutable.value.copy(draft = drafts.getValue(key), loading = false, sending = key in sending)
        } else {
            ComposerState(key = key, draft = drafts[key] ?: MessageDraft(), loading = true, sending = key in sending, queued = queued[key].orEmpty().map { it.text })
        }
        scope.launch {
            try {
                var cleared = emptyList<Attachment>()
                val saved = store.updateMessage(key) { local ->
                    val latest = drafts[key]?.takeIf { it.revision > local.draft.revision } ?: local.draft
                    val op = local.operation
                    val draft = if (op?.id != null && latest.revision == op.revision) {
                        cleared = latest.attachments
                        latest.copy(text = "", attachments = emptyList(), revision = latest.revision + 1)
                    } else latest
                    local.copy(draft = draft)
                }
                val settled = settleDraft(key, saved.draft)
                releaseUnused(cleared.filter { item -> settled.attachments.none { it.uri == item.uri } })
                val missing = withContext(Dispatchers.IO) { settled.attachments.filter { attachments != null && ((!attachments.persisted(it) && it.uri !in transientUris) || !attachments.available(it)) }.map { it.uri }.toSet() }
                if (token != generation) return@launch
                val draft = drafts.getValue(key)
                val unavailable = missing.filterTo(mutableSetOf()) { uri -> draft.attachments.any { it.uri == uri } }
                mutable.value = mutable.value.copy(draft = draft, operation = saved.operation, control = saved.control, stopAcknowledged = saved.control?.let { it.revision > 0 && stopConfirmed(key, it) } == true, loading = false, unavailable = unavailable)
                if (visible) { poll(key, saved.operation); pollControl(key, saved.control) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (token == generation) mutable.value = mutable.value.copy(loading = false, error = "storage")
            }
        }
    }
    /** Estado atual da sessão aberta: limpa a parada pendente e a fila que a conversa já mostrou. Nunca reenvia. */
    fun observe(key: SessionKey, status: String?, entries: List<TerminalEntry>) {
        observed = Observed(key, status, entries)
        if (status != "working" && state.value.key == key && state.value.stopAcknowledged) mutable.value = state.value.copy(stopAcknowledged = false)
        publishQueued(key)
    }
    private fun delivered(key: SessionKey, id: String) {
        val message = awaitingDelivery.remove(id) ?: return
        if (observed?.takeIf { it.key == key }?.let { agentBusy(it.status) } != true) return
        queued[key] = queued[key].orEmpty() + message
        publishQueued(key)
    }
    private fun publishQueued(key: SessionKey) {
        val now = observed?.takeIf { it.key == key } ?: return
        val used = mutableSetOf<String>()
        val left = if (!agentBusy(now.status)) emptyList() else queued[key].orEmpty().mapNotNull { message ->
            val shown = now.entries.firstOrNull { it.id !in used && message.matches(it) }
            if (shown == null) message.copy(seen = message.seen + used) else { used.add(shown.id); null }
        }
        if (left.isEmpty()) queued.remove(key) else queued[key] = left
        if (state.value.key == key) mutable.value = state.value.copy(queued = left.map { it.text })
    }
    fun dismissConfirmation() { mutable.value = mutable.value.copy(error = null) }
    fun close() { generation++; poll?.cancel(); controlPoll?.cancel(); mutable.value = ComposerState() }
    fun edit(text: String = state.value.draft.text, files: List<Attachment> = state.value.draft.attachments) {
        val key = state.value.key ?: return
        if (state.value.loading || text.length > MESSAGE_TEXT_LIMIT) return
        if (text == state.value.draft.text && files == state.value.draft.attachments) return
        val draft = MessageDraft(text, state.value.draft.revision + 1, files)
        drafts[key] = draft
        mutable.value = mutable.value.copy(draft = draft, error = null, errorDetail = null)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { withContext(NonCancellable) { store.updateMessage(key) { if (it.draft.revision < draft.revision) it.copy(draft = draft) else it } } }
            catch (e: Exception) { if (e is CancellationException) throw e; if (state.value.key == key) mutable.value = mutable.value.copy(error = "storage") }
        }
    }
    fun select(uris: List<String>) {
        if (uris.isEmpty()) return
        val manager = attachments ?: return
        selectPrepared { before -> manager.select(uris, before) }
    }

    internal fun selectPrepared(prepare: suspend (List<Attachment>) -> List<Attachment>) {
        val key = state.value.key ?: return
        scope.launch {
            try {
                val ready = state.first { it.key != key || !it.loading }
                if (ready.key != key || ready.error == "storage") return@launch
                val before = ready.draft.attachments
                val selected = prepare(before)
                val added = selected.filterNot { item -> before.any { it.uri == item.uri } }
                val currentState = state.first { it.key != key || !it.loading }
                if (currentState.key == key && currentState.error != "storage") {
                    val current = state.value.draft.attachments
                    if (current.size + added.count { item -> current.none { it.uri == item.uri } } > MAX_ATTACHMENTS) {
                        releaseUnused(added)
                        mutable.value = state.value.copy(error = "attachment")
                    } else {
                        transientUris.addAll(added.map { it.uri })
                        edit(files = current + added.filter { item -> current.none { it.uri == item.uri } })
                    }
                } else releaseUnused(added)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (state.value.key == key) mutable.value = state.value.copy(error = "attachment")
            }
        }
    }
    fun remove(item: Attachment) {
        val key = state.value.key ?: return
        val remaining = state.value.draft.attachments.filterNot { it == item }
        edit(files = remaining)
        mutable.value = mutable.value.copy(unavailable = state.value.unavailable - item.uri)
        val draft = state.value.draft
        scope.launch {
            withContext(NonCancellable) {
                store.updateMessage(key) { if (it.draft.revision < draft.revision) it.copy(draft = draft) else it }
                releaseUnused(listOf(item))
            }
        }
    }
    fun send(agentId: String, confirmed: Boolean = false) = sendMessage(agentId, confirmed, false)
    fun documentAndClose(agentId: String, confirmed: Boolean = false) = sendMessage(agentId, confirmed, true)
    private fun sendMessage(agentId: String, confirmed: Boolean, documentAndClose: Boolean) {
        val current = state.value
        val key = current.key ?: return
        if (!visible || current.loading || key in sending || !eligible(key, agentId)) return
        if (documentAndClose) {
            if (!supportsDocumentClose(key.provider)) return
        } else if ((current.draft.text.isBlank() && current.draft.attachments.isEmpty()) || current.draft.text.length > MESSAGE_TEXT_LIMIT || current.unavailable.isNotEmpty()) return
        val revision = if (documentAndClose) DOCUMENT_CLOSE_REVISION else current.draft.revision
        val requestKey = key to revision
        val idempotent = idempotencySupported()
        val canRetryIdempotently = idempotent && requestKey in requestIds
        val uncertain = if (documentAndClose) current.showUnknownOperation else current.needsResendConfirmation
        if (uncertain && !confirmed && !canRetryIdempotently) { mutable.value = current.copy(error = if (documentAndClose) "confirm-close" else "confirm"); return }
        val draft = if (documentAndClose) MessageDraft(DOCUMENT_CLOSE_TEXT, DOCUMENT_CLOSE_REVISION) else current.draft
        val delivery = if (documentAndClose) "followUp" else messageDelivery(key.provider, deliverAs, asideDelivery(key))
        sending.add(key)
        mutable.value = current.copy(sending = true, error = null, errorDetail = null)
        val queueable = if (key.provider != "commandcode" || draft.text.isBlank()) null else {
            val sent = QueuedMessage(draft.text, emptySet())
            sent.copy(seen = observed?.takeIf { it.key == key }?.entries.orEmpty().filter(sent::matches).map { it.id }.toSet())
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var dispatched = false
            var marked = false
            var previous = current.operation
            var preparing = draft.attachments.isNotEmpty()
            var recipientChanged = false
            draft.attachments.forEach { activeUploads[it.uri] = (activeUploads[it.uri] ?: 0) + 1 }
            try {
                val ids = mutableListOf<String>()
                for ((index, item) in draft.attachments.withIndex()) {
                    if (!visible || !eligible(key, agentId)) {
                        recipientChanged = true
                        throw CancellationException("Recipient changed")
                    }
                    val makeBody = attachmentBody ?: requireNotNull(attachments)::body
                    val sender = requireNotNull(upload)
                    if (state.value.key == key) mutable.value = state.value.copy(progress = "${index + 1}/${draft.attachments.size}")
                    var lastUpdate = 0L
                    val result = wireJson.parseToJsonElement(sender(item.name, item.mime, makeBody(item) { bytes ->
                        if (bytes - lastUpdate >= 262144 || bytes == item.size) {
                            lastUpdate = bytes
                            scope.launch { if (state.value.key == key) mutable.value = state.value.copy(progress = "${index + 1}/${draft.attachments.size} · $bytes bytes") }
                        }
                    })).jsonObject
                    ids.add(requireNotNull(result.string("id")))
                }
                preparing = false
                if (!visible || !eligible(key, agentId)) {
                    recipientChanged = true
                    throw CancellationException("Recipient changed")
                }
                store.updateMessage(key) { local ->
                    val latest = if (!documentAndClose && local.draft.revision < draft.revision) draft else local.draft
                    previous = local.operation
                    local.copy(draft = latest, operation = MessageOperation(status = "unknown", revision = draft.revision))
                }
                marked = true
                if (!visible || !eligible(key, agentId)) {
                    recipientChanged = true
                    throw CancellationException("Recipient changed")
                }
                val requestId = if (idempotent) requestIds.getOrPut(requestKey) { newClientRequestId() } else null
                val body = buildJsonObject {
                    put("agentId", agentId); put("text", draft.text); put("expectedSessionId", key.sessionId)
                    delivery?.let { put("deliverAs", it) }
                    if (ids.isNotEmpty()) put("attachments", buildJsonArray { ids.forEach { add(it) } })
                    requestId?.let { put("clientRequestId", it) }
                }
                dispatched = true
                val response = wireJson.parseToJsonElement(request("/api/messages", body.toString())).jsonObject
                requestIds.remove(requestKey)
                val id = requireNotNull(response.string("id"))
                val status = requireNotNull(response.string("status"))
                val op = MessageOperation(id, status, draft.revision, response.string("error"))
                queueable?.let { awaitingDelivery[id] = it }
                if (status == "delivered") delivered(key, id)
                val saved = withContext(NonCancellable) {
                    store.updateMessage(key) { it.copy(operation = op) }
                    if (documentAndClose) null else settleDraft(key, store.updateMessage(key) { local ->
                        val latest = drafts[key]?.takeIf { it.revision > local.draft.revision } ?: local.draft
                        val next = if (latest.revision == draft.revision) latest.copy(text = "", attachments = emptyList(), revision = latest.revision + 1) else latest
                        local.copy(draft = next)
                    }.draft)
                }
                if (saved != null && saved.attachments.isEmpty()) releaseUnused(draft.attachments)
                if (state.value.key == key) mutable.value = state.value.copy(operation = op)
                if (visible && state.value.key == key) poll(key, op)
            } catch (e: Exception) {
                val conflict = e is ApiException && e.code == "session_changed"
                val definite = e is ApiException && e.status in 400..499
                if (dispatched && definite) requestIds.remove(requestKey)
                withContext(NonCancellable) {
                    if (marked && (!dispatched || definite)) runCatching { store.updateMessage(key) { it.copy(operation = previous) } }
                }
                if (state.value.key == key) mutable.value = state.value.copy(
                    operation = if (dispatched && !definite) MessageOperation(status = "unknown", revision = draft.revision) else previous,
                    errorDetail = (e as? ApiException)?.refusal(),
                    error = when {
                        dispatched && !definite -> null // A própria operação mostra o aviso no rascunho enviado.
                        recipientChanged -> if (documentAndClose) "send-close" else "send"
                        preparing -> "attachment"
                        e is ApiException && e.attachmentsExpired -> "attachments_expired"
                        else -> if (documentAndClose) "send-close" else "send"
                    },
                )
                if (conflict) {
                    if (state.value.key == key) changed()
                } else if (e is ApiException && e.status == 401) unauthorized()
                if (e is CancellationException) throw e
            } finally {
                draft.attachments.forEach { item ->
                    val count = (activeUploads[item.uri] ?: 1) - 1
                    if (count == 0) activeUploads.remove(item.uri) else activeUploads[item.uri] = count
                }
                withContext(NonCancellable) { val pending = pendingRelease.toList(); pendingRelease.removeAll(pending.toSet()); releaseUnused(pending) }
                uploadJobs.remove(key)
                sending.remove(key)
                if (state.value.key == key) mutable.value = state.value.copy(sending = false, progress = null)
            }
        }
        uploadJobs[key] = job
        job.start()
    }
    fun interrupt(agentId: String, confirmed: Boolean = false) = sessionControl(agentId, false, confirmed)
    fun newSession(agentId: String, confirmed: Boolean = false) = sessionControl(agentId, true, confirmed)
    private fun sessionControl(agentId: String, newSession: Boolean, confirmed: Boolean) {
        val current = state.value
        val key = current.key ?: return
        if (!supportsSessionControl(key.provider) || (newSession && !supportsNewSession(key.provider)) || !visible || current.loading || current.sending || key in controlling || !eligible(key, agentId) || current.control?.status in setOf("queued", "sent")) return
        if (current.control?.status == "unknown" && !confirmed) { mutable.value = current.copy(controlError = "confirm"); return }
        controlling.add(key)
        // No controle, `revision` guarda a hora da parada (persistida): separa o turno parado dos seguintes.
        val stopAt = if (newSession) 0L else getTimeMillis()
        scope.launch {
            var dispatched = false
            var marked = false
            val previous = current.control
            try {
                store.updateMessage(key) { it.copy(control = MessageOperation(revision = stopAt)) }
                marked = true
                if (!visible || !eligible(key, agentId)) {
                    store.updateMessage(key) { it.copy(control = previous) }
                    return@launch
                }
                if (state.value.key == key) mutable.value = state.value.copy(control = MessageOperation(revision = stopAt), controlError = null, stopAcknowledged = false)
                val body = buildJsonObject {
                    put("agentId", agentId)
                    if (newSession) put("command", "new") else put("stop", true)
                    put("expectedSessionId", key.sessionId)
                }
                dispatched = true
                val response = wireJson.parseToJsonElement(request("/api/messages/control", body.toString())).jsonObject
                val op = MessageOperation(requireNotNull(response.string("id")), requireNotNull(response.string("status")), stopAt, response.string("error"))
                withContext(NonCancellable) { store.updateMessage(key) { it.copy(control = op) } }
                if (state.value.key == key) mutable.value = state.value.copy(control = op, stopAcknowledged = stopConfirmed(key, op))
                if (visible && state.value.key == key) pollControl(key, op)
            } catch (e: Exception) {
                val definite = e is ApiException && e.status in 400..499
                if (marked && (!dispatched || definite)) withContext(NonCancellable) { store.updateMessage(key) { it.copy(control = previous) } }
                if (state.value.key == key) mutable.value = state.value.copy(control = if (dispatched && !definite) MessageOperation(revision = stopAt) else previous, controlError = if (dispatched && !definite) "unknown" else (e as? ApiException)?.refusal() ?: "failed")
                if (e is ApiException && e.code == "session_changed") {
                    if (state.value.key == key) changed()
                } else if (e is ApiException && e.status == 401) unauthorized()
                if (e is CancellationException) throw e
            } finally { controlling.remove(key) }
        }.also(::trackCommand)
    }
    private fun stopConfirmed(key: SessionKey, op: MessageOperation) = key.provider == "commandcode" && op.status == "delivered"
    fun dismissControlConfirmation() { mutable.value = mutable.value.copy(controlError = null) }

    /** /shake do omp (elide e thinking): libera contexto trocando blocos antigos por referências. */
    fun shake(agentId: String) = ompControl(agentId, "shake") { put("command", "shake") }
    /** Troca o modelo da sessão omp e, se informado, o nível de raciocínio no mesmo pedido. */
    fun setModel(agentId: String, model: String, thinking: String? = null) =
        ompControl(agentId, "model") { modelControlFields(model, thinking) }
    /** Troca o nível de raciocínio da sessão omp. */
    fun setThinking(agentId: String, level: String) = ompControl(agentId, "thinking") { put("thinking", level) }
    /** /compact do Command Code (só com o agente parado; o servidor recusa durante uma etapa). */
    fun compact(agentId: String) = ompControl(agentId, "compact") { put("command", "compact") }

    internal fun slash(agentId: String, catalog: List<Skill>, draft: MessageDraft) {
        val current = state.value
        if (current.loading || current.sending || current.draft != draft || draft.attachments.isNotEmpty() ||
            !catalog.hasCommand(slashName(draft.text)) || !validSlash(draft.text)) return
        ompControl(agentId, "slash", draft) { put("slash", draft.text.trimEnd(' ')) }
    }

    /** Pedido de controle à sessão omp, acompanhado até ela confirmar ou recusar. Sem retry automático. */
    private fun ompControl(agentId: String, kind: String, slashDraft: MessageDraft? = null, fields: JsonObjectBuilder.() -> Unit) {
        val key = state.value.key ?: return
        val supported = if (kind == "slash") composerTools(key.provider) else kind in controlKinds(key.provider)
        if (!supported || !visible || !eligible(key, agentId) || state.value.controlPending) return
        mutable.value = state.value.copy(commandResult = CommandResult(kind, "pending"))
        scope.launch {
            var reason: String? = null
            val result = try {
                val response = wireJson.parseToJsonElement(request("/api/messages/control", buildJsonObject { put("agentId", agentId); fields(); put("expectedSessionId", key.sessionId) }.toString())).jsonObject
                // O servidor só enfileira: acompanha o pedido até a sessão confirmar (delivered) ou recusar (failed).
                val id = requireNotNull(response.string("id"))
                var status = response.string("status")
                reason = response.string("error")
                var tries = 0
                while (status !in setOf("delivered", "failed") && tries++ < 15 && visible && state.value.key == key) {
                    delay(2000)
                    status = try {
                        val latest = wireJson.parseToJsonElement(request("/api/messages/${id.encodeURLPathPart()}", null)).jsonObject
                        reason = latest.string("error")
                        latest.string("status")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ApiException) {
                        when {
                            e.status == 404 -> "unknown"
                            e.status == 401 -> throw e
                            e.status >= 500 || e.status == 408 || e.status == 429 -> status
                            else -> throw e
                        }
                    } catch (_: IOException) {
                        status
                    }
                    if (status == "unknown") break
                }
                when (status) { "delivered" -> "sent"; "failed" -> "failed"; else -> "unknown" }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.code == "session_changed") {
                    if (state.value.key == key) changed()
                } else if (e is ApiException && e.status == 401) unauthorized()
                reason = (e as? ApiException)?.refusal()
                if (e is ApiException && e.status in 400..499) "failed" else "unknown"
            }
            if (state.value.key == key) {
                if (result == "sent" && slashDraft != null && state.value.draft == slashDraft) edit(text = "")
                mutable.value = state.value.copy(commandResult = CommandResult(kind, result, errorReason(reason).takeIf { result == "failed" }))
            }
        }.also(::trackCommand)
    }
    fun dismissCommandResult() { mutable.value = mutable.value.copy(commandResult = null) }
    private fun pollControl(key: SessionKey, operation: MessageOperation?) {
        controlPoll?.cancel()
        if (!visible || operation?.id == null || operation.status in setOf("delivered", "failed")) return
        controlPoll = scope.launch {
            val id = operation.id
            fun currentOperation(): Boolean = visible && state.value.key == key && state.value.control?.id == id
            var op: MessageOperation = operation
            while (currentOperation()) {
                delay(2000)
                try {
                    if (!currentOperation()) break
                    val response = wireJson.parseToJsonElement(request("/api/messages/${id.encodeURLPathPart()}", null)).jsonObject
                    if (!currentOperation()) break
                    op = op.copy(status = requireNotNull(response.string("status")), error = response.string("error"))
                    store.updateMessage(key) { if (it.control?.id == id) it.copy(control = op) else it }
                    if (currentOperation()) mutable.value = state.value.copy(control = op, controlError = op.error, stopAcknowledged = stopConfirmed(key, op))
                    if (op.status in setOf("delivered", "failed", "unknown")) break
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (!currentOperation()) break
                    if (e is ApiException && e.status == 401) { unauthorized(); break }
                    if (e is ApiException && e.status == 404) {
                        op = op.copy(status = "unknown")
                        store.updateMessage(key) { if (it.control?.id == id) it.copy(control = op) else it }
                        if (currentOperation()) mutable.value = state.value.copy(control = op)
                        break
                    }
                }
            }
        }
    }
    private fun poll(key: SessionKey, operation: MessageOperation?) {
        poll?.cancel()
        if (!visible || operation?.id == null || operation.status in setOf("delivered", "failed")) return
        poll = scope.launch {
            var op: MessageOperation = operation
            while (visible && state.value.key == key) {
                delay(2000)
                try {
                    val id = op.id ?: break
                    val encoded = id.encodeURLPathPart()
                    val response = wireJson.parseToJsonElement(request("/api/messages/$encoded", null)).jsonObject
                    op = op.copy(status = requireNotNull(response.string("status")), error = response.string("error"))
                    if (op.status == "delivered") delivered(key, id) else if (op.status == "failed") awaitingDelivery.remove(id)
                    store.updateMessage(key) { if (it.operation?.id == id) it.copy(operation = op) else it }
                    if (state.value.key == key && state.value.operation?.id == id) mutable.value = state.value.copy(operation = op)
                    if (op.status in setOf("delivered", "failed", "unknown")) break
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (e is ApiException && e.status == 401) { unauthorized(); break }
                    if (e is ApiException && e.status == 404) {
                        op = op.copy(status = "unknown")
                        store.updateMessage(key) { if (it.operation?.id == op.id) it.copy(operation = op) else it }
                        if (state.value.key == key && state.value.operation?.id == op.id) mutable.value = state.value.copy(operation = op)
                        break
                    }
                }
            }
        }
    }
}
