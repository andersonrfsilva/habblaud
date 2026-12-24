package br.com.xlinx.habblaud.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import io.ktor.http.encodeURLPathPart
import kotlinx.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Gravações do cache de conversas: duram o processo, não a tela (o descarte cancela o escopo da tela). */
private val persistScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

internal fun launchPersist(scope: CoroutineScope, block: suspend () -> Unit): Job = scope.launch {
    try {
        block()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        // O estado em memória permanece; a próxima gravação tenta persistir de novo.
    }
}

/** A primeira alteração abre a janela de gravação; as demais não adiam o prazo. */
internal class ConversationCacheSchedule(private val scope: CoroutineScope, private val save: () -> Job?) {
    private var pending: Job? = null
    private var write: Job? = null

    fun schedule() {
        if (pending != null) return
        pending = launchPersist(scope) {
            delay(3_000)
            pending = null
            save()?.let { write = it }
        }
    }

    fun flush(force: Boolean = true) {
        if (pending == null && !force) return
        pending?.cancel()
        pending = null
        save()?.let { write = it }
    }

    suspend fun awaitWrite() { write?.join() }
}

 data class ReadingState(
    val sessions: List<SessionItem> = emptyList(), val selected: SessionItem? = null,
    val entries: List<TerminalEntry> = emptyList(), val truncated: Boolean = false,
    val reduced: Boolean = false, val terminalAllowed: Boolean = false,
    val connection: String = "connecting", val error: String? = null,
    val messagesAllowed: Boolean = false, val messageGuard: Boolean = false, val permissionsAllowed: Boolean = false,
    val idempotency: Boolean = false,
    val readingError: String? = null,
    /** Respostas não lidas por sessão (só as com alguma), para o balão da tela principal. */
    val unread: Map<SessionKey, Int> = emptyMap(),
    val marks: Map<SessionKey, SessionMarks> = emptyMap(),
    val reading: ConversationReading = ConversationReading(),
    val readingLoaded: Boolean = false,
    val accounts: List<AccountQuota> = emptyList(),
    val snapshotReady: Boolean = false,
    val accessReady: Boolean = false,
    val recentWindow: RecentWindow? = null,
    val recentRefreshFailed: Boolean = false,
    /** Revisão das anotações no servidor (evento `notes`); mudou = outro cliente gravou, a tela recarrega. */
    val notesRevision: Long? = null,
)

internal fun ReadingState.readingSession(visibleKey: SessionKey?): SessionKey? =
    selected?.takeIf { !it.sub && it.key == visibleKey }?.key

internal inline fun MutableStateFlow<ReadingState>.publishUnread(
    marks: Map<String, Long>, visibleKey: SessionKey? = null, seenId: (SessionKey) -> String,
) {
    update { state ->
        val open = state.readingSession(visibleKey)
        state.copy(unread = state.sessions.filter { it.key != open }
            .associate { it.key to unreadCount(it.replies, marks[seenId(it.key)]) }.filterValues { it > 0 })
    }
}

internal fun ReadingState.streamFailure(status: Int?, conversation: Boolean): ReadingState {
    val reason = when (status) { -1 -> "oversize"; 403 -> "forbidden"; 404 -> "missing"; else -> "network" }
    return if (conversation) copy(readingError = reason) else copy(connection = "offline", error = reason, snapshotReady = false)
}

internal fun ReadingState.streamReconnecting(conversation: Boolean): ReadingState =
    if (conversation) this
    else copy(connection = "reconnecting", error = error.takeUnless { it == "network" })

internal fun ReadingState.conversationConnected(): ReadingState =
    copy(readingError = if (readingError == "network") null else readingError)

internal fun snapshotMatchesSession(snapshot: String, key: SessionKey, agentId: String): Boolean {
    val agents = wireJson.parseToJsonElement(snapshot).jsonObject.objects("agents")
    return agents.any {
        it.string("id") == agentId && it.string("kind") == "main" &&
            it.string("account") == key.account && (it.string("provider") ?: "claude") == key.provider &&
            it.string("sessionId") == key.sessionId
    }
}

internal fun terminalInitMatchesSession(init: JsonObject, key: SessionKey, agentId: String): Boolean? {
    if (init["session"] == null) return null
    val session = init["session"] as? JsonObject
    return init.string("agentId") == agentId && session?.string("account") == key.account &&
        session?.string("provider") == key.provider && session?.string("sessionId") == key.sessionId
}

/**
 * Decide, a cada `init` da conversa de um agente aberto, se a tela continua na sessão. Vale igual para o primeiro
 * `init` e para os repetidos (reconexão, /shake, arquivo reescrito): só sai se o servidor mostra o agente noutra sessão.
 */
internal fun initKeepsSession(snapshotMatches: Boolean, sessions: List<SessionItem>, item: SessionItem): Boolean =
    snapshotMatches && sessions.none { it.agentId == item.agentId && it.key != item.key }

class ReadingController internal constructor(
    private val api: HabblaudApi,
    private val store: LocalStateStore,
    private val scope: CoroutineScope,
    private val recentLoad: RecentLoadState,
    private val unauthorized: () -> Unit,
) {
    constructor(
        api: HabblaudApi,
        store: LocalStateStore,
        scope: CoroutineScope,
        unauthorized: () -> Unit,
    ) : this(api, store, scope, RecentLoadState(), unauthorized)
    private val repository = SessionRepository(api)
    private val streams = ConversationRepository(api)
    private val mutable = MutableStateFlow(ReadingState())
    val state: StateFlow<ReadingState> = mutable
    private var stateJob: Job? = null
    private var networkJob: Job? = null
    private var recentJob: Job? = null
    private var castJob: Job? = null
    private val reconnectSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var sessionsCacheJob: Job? = null
    private var pendingCachedSessions: List<SessionItem>? = null
    private val recentLock = Mutex()
    private var snapshotRevision = 0L
    private var conversationJob: Job? = null
    private var generation = 0
    private var active = false
    private var firstSnapshotHandled = false
    private var liveItem: SessionItem? = null
    private val terminalReady = MutableStateFlow(false)
    internal val liveReady: StateFlow<Boolean> = terminalReady
    // Só a ligação acompanha o texto provisório. Nunca entra no histórico nem no cache.
    internal val liveText = MutableStateFlow<Map<String, TerminalEntry>>(emptyMap())
    private var accessReady = false
    private var readingVisibleKey: SessionKey? = null
    private val conversation = ConversationState()
    private val conversationEpoch = store.conversationEpoch(api.origin)
    val messages = MessageController(api, store, scope, ::canSend, ::changed, unauthorized, idempotencySupported = { mutable.value.idempotency },
        asideDelivery = { key -> mutable.value.selected?.let { it.key == key && it.asideDelivery } == true })
    /** Bate-papo paralelo do agente aberto; fecha junto com a conversa. */
    val asides = AsideController({ path, body -> api.request(path, body?.let { wireJson.parseToJsonElement(it).jsonObject }) }, scope, unauthorized)
    private fun canSend(key: SessionKey, agentId: String): Boolean {
        val current = mutable.value
        return active && accessReady && current.connection == "connected" && current.messagesAllowed && current.messageGuard &&
            (liveItem == null || (terminalReady.value && current.snapshotReady && current.selected?.agentId == agentId &&
                !current.selected.permission)) &&
            current.selected?.key == key && current.sessions.any { it.key == key && it.agentId == agentId && it.canMessage }
    }

    private val marksLock = Mutex()
    /** Marcas que só este aparelho tem (de antes da sincronização, ou de um servidor sem `/api/marks`); sobem em [uploadLocalMarks]. */
    private var savedMarks: Map<String, SessionMarks>? = null
    /** Marcas guardadas no servidor (evento `marks` do stream), iguais em todos os aparelhos. */
    private var serverMarks: Map<SessionKey, SessionMarks> = emptyMap()
    private suspend fun loadMarks() {
        if (savedMarks == null) savedMarks = store.sessionMarks(api.origin)
        publishMarks()
    }
    private fun marksOf(key: SessionKey): SessionMarks {
        val local = savedMarks?.get(store.seenId(key))
        val remote = serverMarks[key]
        return SessionMarks(local?.pinned == true || remote?.pinned == true, local?.favorite == true || remote?.favorite == true)
    }
    private fun publishMarks() {
        mutable.update { state -> state.copy(marks = state.sessions.associate { it.key to marksOf(it.key) }) }
    }
    private suspend fun setLocalMarks(key: SessionKey, marks: SessionMarks) {
        val id = store.seenId(key)
        if (marks == (savedMarks?.get(id) ?: SessionMarks())) return
        store.setSessionMarks(key, marks)
        savedMarks = savedMarks.orEmpty().toMutableMap().apply { if (marks == SessionMarks()) remove(id) else put(id, marks) }
    }
    /**
     * Grava no servidor, que avisa os outros aparelhos; a cópia local deixa de valer. Só o campo mandado muda lá
     * (null = fica como está): outro aparelho marcando a mesma sessão ao mesmo tempo não perde a marca dele.
     */
    private suspend fun sendMarks(key: SessionKey, pinned: Boolean?, favorite: Boolean?) {
        api.request("/api/marks", buildJsonObject {
            put("provider", key.provider); put("account", key.account); put("sessionId", key.sessionId)
            pinned?.let { put("pinned", it) }; favorite?.let { put("favorite", it) }
        })
        val old = serverMarks[key] ?: SessionMarks()
        serverMarks = serverMarks + (key to SessionMarks(pinned ?: old.pinned, favorite ?: old.favorite))
        setLocalMarks(key, SessionMarks())
    }
    /** Sobe as marcas que só este aparelho tem, somadas às do servidor. Só das sessões na lista: a chave local é um hash. */
    private suspend fun uploadLocalMarks() {
        for (session in mutable.value.sessions) {
            val local = savedMarks?.get(store.seenId(session.key)) ?: continue
            sendMarks(session.key, true.takeIf { local.pinned }, true.takeIf { local.favorite })
        }
    }
    private fun marksFailed(e: Exception) {
        if (e is CancellationException) throw e
        if (e is ApiException && e.status == 401) unauthorized()
        else mutable.update { it.copy(error = if (e is IOException) "network" else "storage") }
    }
    private fun serverMarksChanged(data: String) {
        val marks = try {
            wireJson.parseToJsonElement(data).jsonArray.associate { element ->
                val o = element.jsonObject
                val key = SessionKey(api.origin, requireNotNull(o.string("provider")),
                    requireNotNull(o.string("account")), requireNotNull(o.string("sessionId")))
                fun readFlag(name: String): Boolean = requireNotNull(
                    (o[name] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull,
                )
                key to SessionMarks(readFlag("pinned"), readFlag("favorite"))
            }
        } catch (e: IllegalArgumentException) {
            NetworkDiagnostics.record("reader", "parse_error", errorType = e::class.simpleName)
            return
        }
        scope.launch {
            try {
                marksLock.withLock {
                    serverMarks = marks
                    loadMarks()
                    try { uploadLocalMarks() } finally { publishMarks() }
                }
            } catch (e: Exception) { marksFailed(e) }
        }
    }
    fun toggleMark(key: SessionKey, pin: Boolean) {
        if (key.origin != api.origin) return
        scope.launch {
            try {
                marksLock.withLock {
                    loadMarks()
                    val local = savedMarks?.get(store.seenId(key)) ?: SessionMarks()
                    val previous = marksOf(key)
                    val next = if (pin) previous.copy(pinned = !previous.pinned) else previous.copy(favorite = !previous.favorite)
                    // Vai o campo tocado; o outro só se este aparelho ainda guarda a marca dele, que sobe junto.
                    try { sendMarks(key, if (pin) next.pinned else true.takeIf { local.pinned }, if (pin) true.takeIf { local.favorite } else next.favorite) }
                    catch (e: ApiException) {
                        // Servidor anterior à sincronização: a marca fica só neste aparelho, como antes.
                        if (e.status != 404) throw e
                        setLocalMarks(key, next)
                    }
                    publishMarks()
                    mutable.update { if (it.error == "storage" || (it.error == "network" && it.connection == "connected")) it.copy(error = null) else it }
                }
            } catch (e: Exception) { marksFailed(e) }
        }
    }
    private var restore: SessionKey? = null
    private var restoreLoaded = false

    internal fun startLive(item: SessionItem) {
        check(!active && liveItem == null)
        require(item.key.origin == api.origin && !item.sub && item.agentId != null)
        liveItem = item
        cancelRestore()
        mutable.update { it.copy(selected = item) }
        start()
    }

    fun start() {
        if (active) return
        active = true
        accessReady = false
        firstSnapshotHandled = false
        messages.start()
        if (liveItem == null) {
            asides.resume()
            if (savedMarks == null) scope.launch {
                try { marksLock.withLock { loadMarks() } }
                catch (e: Exception) { marksFailed(e) }
            }
        }
        networkJob?.cancel()
        networkJob = scope.launch {
            debouncedNetworkChanges().collect {
                if (active) reconnectSignal.tryEmit(Unit)
            }
        }
        startStateJob()
    }

    private fun startStateJob() {
        stateJob?.cancel()
        stateJob = scope.launch {
            try {
                if (liveItem == null && mutable.value.sessions.isEmpty()) {
                    val cached = try {
                        store.cachedSessions(api.origin)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (cached.isNotEmpty() && active && mutable.value.sessions.isEmpty()) {
                        mutable.update { if (it.sessions.isEmpty()) it.copy(sessions = cached, snapshotReady = false) else it }
                    }
                }
                var retry = 2000L
                while (true) {
                    try {
                        repository.refreshAccess()
                        accessReady = repository.accessLoaded
                        mutable.update {
                            it.copy(
                                terminalAllowed = repository.terminalAllowed,
                                messagesAllowed = repository.messagesAllowed,
                                messageGuard = repository.messageGuard,
                                permissionsAllowed = repository.permissionsAllowed,
                                idempotency = repository.idempotency,
                                accessReady = repository.accessLoaded,
                                recentWindow = repository.recentWindow,
                                recentRefreshFailed = false,
                            )
                        }
                        break
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        if (e is ApiException && e.status == 401) {
                            NetworkDiagnostics.record("reader", "failure", status = e.status, errorType = e::class.simpleName)
                            throw e
                        }
                        if (e is ApiException && e.status in listOf(403, 404)) {
                            NetworkDiagnostics.record("reader", "failure", status = e.status, errorType = e::class.simpleName)
                            mutable.update {
                                it.copy(connection = "offline", error = if (e.status == 403) "forbidden" else "missing")
                            }
                            return@launch
                        }
                        val waitMs = maxOf(retry, retryAfterMillis((e as? ApiException)?.retryAfter))
                        NetworkDiagnostics.record("reader", "failure", status = (e as? ApiException)?.status, errorType = e::class.simpleName, backoffMs = waitMs)
                        mutable.update { it.copy(connection = "offline", error = "network") }
                        retry = if (awaitRetryOrWakeup(waitMs, reconnectSignal)) 2000L else (retry * 2).coerceAtMost(30000)
                    }
                }
                if (liveItem == null) {
                    if (!recentLoad.value.loading && recentJob?.isActive != true) {
                        recentJob = scope.launch { refreshRecent(manual = false) }
                    }
                    if (castJob?.isActive != true) {
                        castJob = scope.launch {
                            val loaded = try {
                                repository.refreshCast()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: ApiException) {
                                if (e.status == 401) unauthorized()
                                false
                            } catch (_: Exception) {
                                false
                            }
                            if (loaded && active) reconcileSessions(repository.sessions())
                        }
                    }
                }
                if (!restoreLoaded) {
                    val saved = store.lastSession()?.takeIf { it.origin == api.origin }
                    // A leitura pode suspender enquanto uma notificação decide qual sessão abrir.
                    if (!restoreLoaded) {
                        restore = saved
                        restoreLoaded = true
                    }
                }
                if (liveItem == null && seen == null) seen = store.seenReplies(api.origin)
                var connectionCount = 0
                var needsRecentOnSnapshot = false
                streams.stream(path = { "/api/stream?view=reader" }, wakeup = reconnectSignal).collect { event ->
                    when (event) {
                        is StreamEvent.Connected -> {
                            connectionCount++
                            needsRecentOnSnapshot = connectionCount > 1
                            mutable.update {
                                it.copy(connection = "connected", error = it.error.takeUnless { error -> error == "network" }, snapshotReady = false)
                            }
                        }
                        is StreamEvent.Reconnecting -> mutable.update { it.streamReconnecting(conversation = false) }
                        is StreamEvent.Failure -> failure(event, conversation = false)
                        is StreamEvent.Data -> when (event.type) {
                            "snapshot" -> {
                                val snapshot = try { parseReaderSnapshot(event.data) }
                                catch (e: IllegalArgumentException) {
                                    NetworkDiagnostics.record("reader", "parse_error", errorType = e::class.simpleName)
                                    return@collect
                                }
                                applySnapshot(snapshot)
                                if (liveItem == null && (repository.recentStale || needsRecentOnSnapshot) && !recentLoad.value.loading && recentJob?.isActive != true) {
                                    needsRecentOnSnapshot = false
                                    recentJob = scope.launch { refreshRecent(manual = false) }
                                }
                            }
                            "marks" -> if (liveItem == null) serverMarksChanged(event.data)
                            "notes" -> event.data.trim().toLongOrNull()?.let { rev -> mutable.update { it.copy(notesRevision = rev) } }
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                NetworkDiagnostics.record("reader", "failure", status = (e as? ApiException)?.status, errorType = e::class.simpleName)
                if (e is ApiException && e.status == 401) unauthorized()
                else if (e is ApiException && e.status in listOf(403, 404)) {
                    mutable.update { it.copy(connection = "offline", error = if (e.status == 403) "forbidden" else "missing") }
                } else mutable.update { it.copy(connection = "offline", error = "network") }
            }
        }
    }

    internal suspend fun refreshRecent(manual: Boolean): Boolean = recentLock.withLock {
        if (!active || !repository.accessLoaded || (!manual && recentLoad.value.loading)) return@withLock false
        val loaded = try {
            repository.refreshRecent(recentLoad.value.step)
        } catch (e: Exception) {
            // A troca de login ou ida ao fundo pode cancelar só a requisição, não o lote.
            currentCoroutineContext().ensureActive()
            if (e is ApiException && e.status == 401) unauthorized()
            else if (e !is CancellationException && manual && active) mutable.update { it.copy(recentRefreshFailed = true) }
            return@withLock false
        }
        if (!active) return@withLock false
        reconcileSessions(repository.sessions())
        if (mutable.value.recentRefreshFailed) mutable.update { it.copy(recentRefreshFailed = false) }
        loaded
    }

    internal suspend fun reloadSessions() {
        if (!active) return
        reconnectSignal.tryEmit(Unit)
        if (stateJob?.isActive != true) startStateJob()
        val job = stateJob
        refreshRecent(manual = true)
        if (!active || stateJob != job) return
        val revision = snapshotRevision
        try {
            val data = api.request("/api/snapshot")
            // Um snapshot recebido pelo SSE durante o pedido já atualizou a lista.
            if (active && stateJob == job && revision == snapshotRevision) applySnapshot(parseReaderSnapshot(data))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val event = if (e is IllegalArgumentException) "parse_error" else "failure"
            NetworkDiagnostics.record("reader", event, status = (e as? ApiException)?.status, errorType = e::class.simpleName)
            if (!active || stateJob != job) return
            if (e is ApiException && e.status == 401) unauthorized()
            else if (revision == snapshotRevision) mutable.update { it.copy(recentRefreshFailed = true) }
        }
    }

    private fun parseReaderSnapshot(data: String): JsonObject = wireJson.parseToJsonElement(data).jsonObject.also { root ->
        requireNotNull(root["agents"]) { "missing agents" }.jsonArray.forEach { it.jsonObject }
        for (field in listOf("rooms", "accounts")) root[field]?.jsonArray?.forEach { it.jsonObject }
    }

    private fun applySnapshot(snapshot: JsonObject) {
        val sessions = repository.snapshot(snapshot)
        snapshotRevision++
        reconcileSessions(sessions, if (liveItem == null) parseAccounts(snapshot) else emptyList())
        scheduleSessionsCacheSave(sessions)
    }

    private fun scheduleSessionsCacheSave(sessions: List<SessionItem>) {
        if (liveItem != null) return
        pendingCachedSessions = sessions
        if (sessionsCacheJob != null) return
        sessionsCacheJob = launchPersist(persistScope) {
            delay(5_000)
            sessionsCacheJob = null
            val snapshot = pendingCachedSessions ?: return@launchPersist
            pendingCachedSessions = null
            store.setCachedSessions(api.origin, snapshot)
        }
    }

    private fun flushSessionsCacheSave() {
        val snapshot = pendingCachedSessions ?: return
        pendingCachedSessions = null
        sessionsCacheJob?.cancel()
        sessionsCacheJob = null
        launchPersist(persistScope) { store.setCachedSessions(api.origin, snapshot) }
    }

    private fun reconcileSessions(sessions: List<SessionItem>, accounts: List<AccountQuota>? = null) {
        val firstSnapshot = accounts != null && !firstSnapshotHandled
        val previous = mutable.value
        val selected = previous.selected
        val target = liveItem
        val terminalAllowed = if (target == null) repository.terminalAllowed else previous.terminalAllowed
        val liveSession = target?.let { item -> sessions.find { it.key == item.key && it.agentId == item.agentId } }
        if (target != null && selected != null && liveSession == null) changed()
        else if (!terminalAllowed && previous.terminalAllowed && selected != null) close()
        else if (selected?.agentId != null && sessions.any { it.agentId == selected.agentId && it.key != selected.key }) changed()
        // A conversa de um subagente não está na lista: segue aberta como está até o leitor fechar.
        mutable.update { state ->
            val ready = accounts != null || state.snapshotReady
            val loadedAccess = repository.accessLoaded
            state.copy(
                sessions = sessions, accounts = accounts ?: state.accounts, terminalAllowed = terminalAllowed,
                recentWindow = repository.recentWindow,
                snapshotReady = ready,
                accessReady = loadedAccess,
                selected = state.selected?.let { selectedItem ->
                    if (target != null) liveSession
                    else if (selectedItem.sub) sessions.firstNotNullOfOrNull { parent ->
                        parent.subagents.find { it.id == selectedItem.agentId }?.let { subSession(parent, it) }
                    } ?: selectedItem.copy(status = "done")
                    else sessions.find { it.key == selectedItem.key }
                        ?: if (selectedItem.agentId != null && (!ready || repository.recentStale)) selectedItem
                        else selectedItem.copy(agentId = null, canMessage = false)
                },
            )
        }
        if (target == null) publishMarks()
        accessReady = repository.accessLoaded
        if (accounts != null) firstSnapshotHandled = true
        resolveRestore(sessions)
        if (firstSnapshot && conversationJob?.isActive != true) mutable.value.selected?.let(::open)
        refreshUnread()
    }

    private fun resolveRestore(sessions: List<SessionItem>) {
        val key = restore ?: return
        val item = sessions.find { it.key == key } ?: return
        restore = null
        open(item)
    }

    fun stop() {
        cacheSave.flush(force = active)
        flushSessionsCacheSave()
        if (!active) return
        terminalReady.value = false
        saveSeen(0); active = false; accessReady = false; firstSnapshotHandled = false; generation++
        readingVisibleKey = null
        networkJob?.cancel(); networkJob = null
        stateJob?.cancel(); conversationJob?.cancel(); recentJob?.cancel(); castJob?.cancel()
        pendingSummaries.values.toList().forEach { it.cancel() }; pendingSummaries.clear()
        messages.stop(); asides.pause(); api.cancelCalls()
        mutable.update {
            it.copy(connection = "offline", snapshotReady = false, accessReady = false, readingError = if (it.selected != null && it.readingError == null) "network" else it.readingError)
        }
    }
    fun close() {
        terminalReady.value = false
        cacheSave.flush(); cachedKey = null; dropSummaries(); generation++; conversationJob?.cancel()
        // A gravação já capturou o histórico; open() aguarda a escrita antes de reler o cache.
        conversation.init(emptyList(), truncated = false)
        messages.close(); asides.close(); restore = null; readingVisibleKey = null
        if (liveItem == null) {
            val write = store.conversationWrite(api.origin, conversationEpoch)
            launchPersist(scope) { store.setLastSession(null, write) }
        }
        mutable.update { it.copy(selected = null, entries = emptyList(), error = null, readingError = null) }
        refreshUnread()
    }
    /** Até quando cada conversa foi lida (`LocalStateStore.seenId` → hora do servidor); null até ler do aparelho. */
    private var seen: Map<String, Long>? = null
    private var seenJob: Job? = null
    fun setReadingVisible(key: SessionKey, visible: Boolean) {
        val next = when {
            visible && active && mutable.value.selected?.key == key -> key
            !visible && readingVisibleKey == key -> null
            else -> return
        }
        if (readingVisibleKey != next) {
            readingVisibleKey = next
            refreshUnread()
        }
    }

    /** Atualiza as marcas só quando a conversa está visível e seguindo o fim. */
    private fun refreshUnread() {
        val current = seen ?: return
        val state = mutable.value
        val now = repository.serverTime
        val open = state.readingSession(readingVisibleKey)
        val next = if (now > 0) updatedSeen(current, state.sessions.filter { it.agentId != null }.map { store.seenId(it.key) }, open?.let(store::seenId), now) else null
        if (next != null) { seen = next; saveSeen(2_000) }
        mutable.publishUnread(next ?: current, readingVisibleKey, store::seenId)
    }
    private fun saveSeen(delayMs: Long) {
        val marks = seen ?: return
        seenJob?.cancel()
        // Escopo próprio, como as conversas: stop() roda no descarte da tela.
        seenJob = launchPersist(persistScope) { delay(delayMs); store.setSeenReplies(api.origin, marks, conversationEpoch) }
    }
    /** Sessão cuja conversa está em `conversation` (veio do aparelho ou do servidor) e pode ser guardada. */
    private var cachedKey: SessionKey? = null
    private val cacheSave = ConversationCacheSchedule(scope, ::save)
    /** Resumos da conversa aberta (`summaryKey` → resumo): gravados no mesmo arquivo dela, para não pedir de novo. */
    private val summaries = HashMap<String, String>()
    fun summary(entry: TerminalEntry): String? = summaries[summaryKey(entry)]
    private var reading = ConversationReading()
    fun readingPosition(): ReadingPosition = reading.position
    fun expand(key: SessionKey, id: String, open: Boolean) {
        if (mutable.value.selected?.key != key || !mutable.value.readingLoaded) return
        val expanded = reading.expand(id, open)
        reading = expanded
        mutable.update { it.copy(reading = expanded) }
        scheduleCacheSave()
    }
    fun position(key: SessionKey, position: ReadingPosition) {
        if (mutable.value.selected?.key != key || !mutable.value.readingLoaded || reading.position == position) return
        reading = reading.copy(position = position)
        scheduleCacheSave()
    }
    /** Resumos pedidos e ainda sem resposta: o mesmo item não pede duas vezes. */
    private val pendingSummaries = HashMap<String, Deferred<Result<String>>>()
    /**
     * Pede o resumo ao servidor e guarda na conversa aberta, se ela ainda for a mesma quando a resposta chegar. O
     * pedido roda no escopo do controlador: o item sair da tela ao rolar não cancela, e o resumo fica guardado.
     */
    suspend fun summarize(entry: TerminalEntry, text: String): String {
        val key = summaryKey(entry)
        summaries[key]?.let { return it }
        if (!active) throw kotlinx.coroutines.CancellationException("Application is not active")
        val token = generation
        // runCatching: a falha volta para quem espera sem derrubar o escopo do controlador.
        val job = pendingSummaries[key] ?: scope.async {
            runCatching { api.summary(text) }.onSuccess { if (token == generation) { summaries[key] = it; scheduleCacheSave() } }
        }.also { job -> pendingSummaries[key] = job; job.invokeOnCompletion { if (pendingSummaries[key] === job) pendingSummaries.remove(key) } }
        return job.await().getOrThrow()
    }
    private fun dropSummaries() { summaries.clear(); pendingSummaries.values.forEach { it.cancel() }; pendingSummaries.clear() }
    private fun scheduleCacheSave() {
        if (cachedKey != null) cacheSave.schedule()
    }
    private fun save(): Job? {
        val key = cachedKey ?: return null
        val entries = conversation.snapshot()
        val truncated = conversation.truncated
        val kept = HashMap(summaries)
        val savedReading = reading
        val write = store.conversationWrite(api.origin, conversationEpoch)
        // Escopo próprio: stop()/close() rodam no descarte da tela, quando `scope` já foi cancelado.
        return launchPersist(persistScope) { store.setConversation(key, entries, truncated, write, kept, savedReading) }
    }
    private fun publishConversation() {
        val entries = conversation.snapshot()
        val truncated = conversation.truncated
        val reduced = conversation.reduced
        mutable.update { it.copy(entries = entries, truncated = truncated, reduced = reduced) }
        if (liveText.value.isNotEmpty()) liveText.update { pending ->
            pending.filterKeys { id -> entries.none { it.streamId == id } }
        }
    }
    private fun changed() { close(); mutable.update { it.copy(error = "changed") } }
    private fun failure(event: StreamEvent.Failure, conversation: Boolean) {
        if (event.status == 401) { unauthorized(); return }
        mutable.update { it.streamFailure(event.status, conversation) }
    }
    /** Outra conversa foi pedida em outro servidor: este não restaura a última dele. */
    fun cancelRestore() { restore = null; restoreLoaded = true }

    /** Abre a sessão tocada numa notificação; se a lista ainda não chegou, abre quando ela chegar. */
    fun openKey(key: SessionKey) {
        if (key.origin != api.origin) return
        val item = mutable.value.sessions.find { it.key == key }
        if (item != null) open(item) else { restore = key; restoreLoaded = true }
    }
    fun open(item: SessionItem) {
        val target = liveItem
        if (target != null && (item.key != target.key || item.agentId != target.agentId)) return
        terminalReady.value = false
        val cacheable = target == null && !item.sub
        val sameSession = mutable.value.selected?.key == item.key
        val resuming = sameSession && cachedKey == item.key && mutable.value.entries.isNotEmpty()
        if (!sameSession) readingVisibleKey = null
        generation++; val token = generation
        conversationJob?.cancel()
        if (resuming) {
            mutable.update { it.copy(selected = item, error = null) }
        } else {
            cacheSave.flush(); cachedKey = null; dropSummaries()
            val emptyReading = ConversationReading()
            reading = emptyReading
            mutable.update { it.copy(selected = item, entries = emptyList(), truncated = false, reduced = false, error = null, readingError = null, reading = emptyReading, readingLoaded = false) }
        }
        refreshUnread()
        if (!resuming || messages.state.value.key != item.key) messages.open(item.key)
        if (!sameSession) asides.close()
        if (!active || !accessReady || !mutable.value.terminalAllowed) return
        val base = if (item.agentId != null) "/api/agents/${encode(item.agentId)}/terminal" else "/api/sessions/${encode(item.key.account)}/${encode(item.key.sessionId)}/terminal"
        if (cacheable) { val write = store.conversationWrite(api.origin, conversationEpoch); launchPersist(scope) { store.setLastSession(item.key, write) } }
        conversationJob = scope.launch {
            if (!resuming) {
                // O que já foi lido aparece na hora; o servidor manda só o que veio depois da última entrada guardada.
                // Subagentes não ficam guardados: são conversas curtas, e cada uma viraria um arquivo a mais no aparelho.
                // Voltar imediatamente não pode ler o arquivo anterior à gravação feita no fechamento.
                cacheSave.awaitWrite()
                if (token != generation) return@launch
                val cached = if (cacheable) store.conversation(item.key) else null
                if (token != generation) return@launch
                val loadedReading = cached?.reading ?: ConversationReading()
                reading = loadedReading
                mutable.update { it.copy(reading = loadedReading, readingLoaded = true) }
                if (cached != null && cached.entries.isNotEmpty()) {
                    conversation.init(cached.entries, cached.truncated)
                    summaries.putAll(cached.summaries)
                    cachedKey = item.key
                    publishConversation()
                }
            }
            var initialized = false
            streams.stream(path = {
                val last = if (cachedKey == item.key || initialized) conversation.resumeAnchor() else null
                val path = if (last == null) base else "$base?after=${encode(last.id)}&at=${last.at}"
                if (target == null) path else path + (if (last == null) "?" else "&") + "live=1"
            }, onDisconnect = {
                if (target != null && token == generation) terminalReady.value = false
            }, wakeup = reconnectSignal).collect { event ->
                if (token != generation) return@collect
                when (event) {
                    is StreamEvent.Connected -> mutable.update { it.conversationConnected() }
                    is StreamEvent.Reconnecting -> {
                        terminalReady.value = false
                        mutable.update { it.streamReconnecting(conversation = true) }
                    }
                    is StreamEvent.Failure -> {
                        terminalReady.value = false
                        failure(event, conversation = true)
                    }
                    is StreamEvent.Data -> try {
                        if (event.type == "live_text") {
                            if (target != null && initialized && terminalReady.value) {
                                val obj = wireJson.parseToJsonElement(event.data).jsonObject
                                if (obj.string("sessionId") != target.key.sessionId) return@collect
                                val id = obj.string("streamId") ?: return@collect
                                val text = obj.string("text") ?: return@collect
                                if (mutable.value.entries.any { it.streamId == id }) return@collect
                                liveText.update { pending ->
                                    if (id !in pending && pending.size >= 16) pending
                                    else pending + (id to TerminalEntry(id, "assistant", text, streamId = id))
                                }
                            }
                            return@collect
                        }
                        if (event.type == "init") {
                            val obj = wireJson.parseToJsonElement(event.data).jsonObject
                            // Reenvio da conversa não é troca de sessão. Servidores antigos não identificam a sessão no init.
                            if (item.agentId != null && !item.sub) {
                                // A conferência da sessão também tolera falha passageira: até 3 tentativas antes de desistir.
                                var matches = terminalInitMatchesSession(obj, item.key, item.agentId)
                                var attempt = 0
                                while (matches == null) {
                                    try { matches = snapshotMatchesSession(api.request("/api/snapshot"), item.key, item.agentId) } catch (e: Exception) {
                                        if (e is kotlinx.coroutines.CancellationException) throw e
                                        if (e is ApiException && e.status == 401) { unauthorized(); return@collect }
                                        val transient = if (e is ApiException) e.status >= 500 || e.status == 408 || e.status == 429 else e is IOException
                                        if (!transient || ++attempt >= FAILURES_BEFORE_NOTICE) {
                                            mutable.update { it.copy(readingError = "network") }
                                            return@collect
                                        }
                                        delay(maxOf(1000L * attempt, retryAfterMillis((e as? ApiException)?.retryAfter)))
                                        if (token != generation) return@collect
                                    }
                                }
                                if (token != generation) return@collect
                                if (!initKeepsSession(matches == true, mutable.value.sessions, item)) {
                                    changed(); return@collect
                                }
                            }
                            val items = if (target != null) requireNotNull(obj["entries"]).jsonArray.map { it.jsonObject }
                                .mapNotNull(TerminalEntry::parse)
                            else obj.objects("entries").mapNotNull(TerminalEntry::parse)
                            // `after` = o servidor achou a última entrada guardada e mandou só o resto: soma ao que já está na tela.
                            if (obj.string("after") != null && (cachedKey == item.key || initialized) &&
                                conversation.resumeAnchor()?.id == obj.string("after")) conversation.append(items)
                            else conversation.init(items, obj.flag("truncated"))
                            if (cacheable) cachedKey = item.key
                            initialized = true
                        } else if (event.type == "append" && initialized && (target == null || terminalReady.value)) {
                            conversation.append(wireJson.parseToJsonElement(event.data).jsonArray.mapNotNull { (it as? kotlinx.serialization.json.JsonObject)?.let(TerminalEntry::parse) })
                        }
                        scheduleCacheSave()
                        publishConversation()
                        if (target != null && event.type == "init") terminalReady.value = true
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        val oversized = e is SseLimitException || e.message == "event-too-large"
                        NetworkDiagnostics.record("terminal", "parse_error", status = if (oversized) -1 else null, errorType = e::class.simpleName)
                        terminalReady.value = false
                        if (oversized) {
                            mutable.update { it.copy(readingError = "oversize") }
                            conversationJob?.cancel()
                        } else {
                            mutable.update { it.copy(readingError = "network") }
                        }
                    }
                }
            }
        }
    }
    private fun encode(value: String) = value.encodeURLPathPart()
}
