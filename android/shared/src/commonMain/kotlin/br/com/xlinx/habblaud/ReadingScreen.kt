package br.com.xlinx.habblaud

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.collectAsState
import br.com.xlinx.habblaud.resources.*
import org.jetbrains.compose.resources.*
import androidx.compose.ui.platform.testTag

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.ui.unit.DpOffset
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalCursorBlinkEnabled
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import br.com.xlinx.habblaud.data.*
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.model.rememberMarkdownState
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

val notificationSession = MutableStateFlow<SessionKey?>(null)
val pendingNotificationList = MutableStateFlow(false)
val pendingNotificationPermission = MutableStateFlow<Pair<SessionKey, String>?>(null)

@Composable
internal fun statusDotColor(connection: String?): Color = when (connection) {
    "reconnecting" -> warningColor()
    else -> connectionColor(connection)
}

internal fun statusLabelResource(connection: String?): StringResource = when (connection) {
    "connected" -> Res.string.reading_connected
    "reconnecting" -> Res.string.reading_reconnecting
    "connecting" -> Res.string.reading_connecting
    else -> Res.string.reading_offline
}

internal fun readingErrorResource(error: String): StringResource = when (error) {
    "changed" -> Res.string.session_changed
    "storage" -> Res.string.storage_error
    "forbidden" -> Res.string.terminal_blocked
    "missing" -> Res.string.reading_missing
    "oversize" -> Res.string.reading_oversize
    else -> Res.string.network_error
}

internal fun actionsAvailable(state: ReadingState, loginRequired: Boolean, selectedPermission: Boolean): Boolean =
    !loginRequired && state.connection == "connected" && (state.terminalAllowed || selectedPermission)

internal fun ompTools(provider: String?) = provider == "omp"
internal fun reliableContext(provider: String?, tokens: Long?, window: Long?) =
    (provider == "omp" || provider == "claude" || provider == "codex" || provider == "commandcode") && tokens != null && window != null
internal fun deliveryModes(provider: String?, asideDelivery: Boolean = false): List<String> = when (provider) {
    "omp" -> listOf("aside", "followUp", "steer")
    "commandcode" -> if (asideDelivery) listOf("aside", "followUp", "steer") else listOf("followUp", "steer")
    "zeroclaw" -> listOf("followUp", "steer")
    else -> emptyList()
}
internal fun thinkingLevels(provider: String?): List<String> = if (provider == "commandcode") COMMANDCODE_THINKING_LEVELS else THINKING_LEVELS
internal fun stopLabel(provider: String?, stopNow: Boolean): StringResource =
    if (provider == "commandcode" && !stopNow) Res.string.stop_after_step else Res.string.stop_agent
/** Bate-papo paralelo: agente principal do omp; no Command Code, só com mensagens disponíveis. */
internal fun asideAvailable(item: SessionItem?): Boolean = item != null && item.agentId != null && !item.sub &&
    (item.key.provider == "omp" || (item.key.provider == "commandcode" && item.canMessage))
/** «Nova sessão»: o Command Code troca de conversa pelo elenco, só quem o Habblaud abriu. */
internal fun offersNewSession(item: SessionItem?): Boolean = supportsNewSession(item?.key?.provider) ||
    (item?.key?.provider == "commandcode" && item.castOpened && item.cast != null)

/** A mesma regra para o menu, o atalho e a confirmação. */
internal fun canStartNewSession(item: SessionItem?, state: ReadingState, composer: ComposerState): Boolean =
    item != null && offersNewSession(item) && sessionControlsAvailable(item, state) &&
        !composer.loading && !composer.sending && !composer.controlPending &&
        (item.key.provider != "commandcode" || item.status == "idle")

internal fun newSessionTarget(sessions: List<SessionItem>, previous: SessionKey, agentId: String): SessionItem? =
    sessions.firstOrNull { it.agentId == agentId && it.key.origin == previous.origin &&
        it.key.provider == previous.provider && it.key.account == previous.account && it.key != previous }
internal fun sessionControlsAvailable(item: SessionItem?, state: ReadingState): Boolean =
    item != null && supportsSessionControl(item.key.provider) && item.agentId != null && !item.sub &&
        item.canMessage && state.messagesAllowed && state.messageGuard && state.connection == "connected"

internal data class ModelShortcutChoice(val model: String, val thinking: String?, val selected: Boolean, val enabled: Boolean)

internal fun modelShortcutChoices(
    slots: List<String?>, canControl: Boolean, currentModel: String?, currentThinking: String?,
    models: List<String>, pending: Boolean,
): List<ModelShortcutChoice> {
    if (!canControl || slots.isEmpty()) return emptyList()
    val current = menuCurrentModel(currentModel, models)
    return slots.mapNotNull { value ->
        value?.let {
            val (model, thinking) = splitRole(it)
            ModelShortcutChoice(model, thinking, model == current && (thinking == null || thinking == currentThinking),
                !pending && (models.isEmpty() || model in models))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadingScreen(apis: Map<String, HabblaudApi>, downloadCenter: (String) -> DownloadCenter, needsLogin: Set<String>, store: LocalStateStore, onUnauthorized: (String) -> Unit, onLogin: (String?) -> Unit, onLogout: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val modelShortcuts by store.modelShortcuts.collectAsState(initial = emptyList())
    val summarizeReplies by store.summarize.collectAsState(initial = false)
    val modelOrderByPrice by store.modelOrderByPrice.collectAsState(initial = false)
    val recentLoad = remember { RecentLoadState() }
    val controllers = linkedMapOf<String, ReadingController>()
    val states = linkedMapOf<String, ReadingState>()
    val owner = LocalLifecycleOwner.current
    apis.forEach { (origin, api) -> key(origin) {
        val controller = remember(api) { ReadingController(api, store, scope, recentLoad) { onUnauthorized(origin) } }
        controllers[origin] = controller
        val state by controller.state.collectAsStateWithLifecycle()
        states[origin] = state
        val loginRequired = origin in needsLogin
        DisposableEffect(owner, controller, loginRequired) {
            val observer = LifecycleEventObserver { _, event ->
                if (!loginRequired && event == Lifecycle.Event.ON_START) controller.start()
                if (event == Lifecycle.Event.ON_STOP) controller.stop()
            }
            owner.lifecycle.addObserver(observer)
            if (!loginRequired && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) controller.start() else controller.stop()
            onDispose { owner.lifecycle.removeObserver(observer); controller.stop() }
        }
    } }
    val recentPage by recentLoad.state.collectAsStateWithLifecycle()
    val recentWindows = states.filterKeys { it !in needsLogin }.values.mapNotNull { it.recentWindow }
    val recentFooter = recentFooter(recentWindows, recentPage)
    fun loadMoreRecent() {
        if (!recentFooter.canLoadMore) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val next = recentLoad.begin() ?: return@launch
            var anyLoaded = false
            try {
                anyLoaded = controllers.filterKeys { it !in needsLogin }.values
                    .map { async { it.refreshRecent(manual = true) } }.awaitAll().any { it }
            } finally {
                recentLoad.finish(next, anyLoaded)
            }
        }
    }
    var savedFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val filter = savedFilter?.takeIf { it in apis }
    LaunchedEffect(apis.keys) { if (savedFilter !in apis) savedFilter = null }
    var resumeRequest by remember { mutableStateOf<SessionKey?>(null) }
    fun open(item: SessionItem) {
        resumeRequest = null
        controllers.filterKeys { it != item.key.origin }.values.forEach { if (it.state.value.selected != null) it.close() }
        controllers.getValue(item.key.origin).open(item)
    }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var permissionSession by remember { mutableStateOf<SessionItem?>(null) }
    var notificationRequest by remember { mutableStateOf<Pair<SessionKey, String>?>(null) }
    val openList by pendingNotificationList.collectAsStateWithLifecycle()
    LaunchedEffect(openList) {
        if (openList) {
            controllers.values.forEach {
                it.cancelRestore()
                if (it.state.value.selected != null) it.close()
            }
            settingsOpen = false
            notificationRequest = null
            permissionSession = null
            pendingNotificationList.value = false
        }
    }
    val pending by pendingSession.collectAsStateWithLifecycle()
    LaunchedEffect(pending) { pending?.let { target ->
        settingsOpen = false
        notificationRequest = pendingNotificationPermission.value?.takeIf { it.first == target }
        pendingNotificationPermission.value = null
        permissionSession = null
        controllers[target.origin]?.let { controller ->
            controllers.filterKeys { it != target.origin }.values.forEach {
                it.cancelRestore()
                if (it.state.value.selected != null) it.close()
            }
            controller.openKey(target)
        }
        pendingSession.value = null
    } }
    val selectedOrigin = states.entries.firstOrNull { it.value.selected != null }?.key
    val listOrigin = filter ?: apis.keys.first()
    val actionOrigin = selectedOrigin ?: listOrigin
    val api = apis.getValue(actionOrigin)
    val controller = controllers.getValue(actionOrigin)
    val downloads = downloadCenter(actionOrigin)
    val combinedConnection = when {
        needsLogin.isNotEmpty() || states.values.any { it.connection == "offline" } -> "offline"
        states.values.any { it.connection == "reconnecting" } -> "reconnecting"
        states.values.any { it.connection == "connecting" } -> "connecting"
        else -> "connected"
    }
    fun mergedFrom(base: String) = states.getValue(base).copy(
        sessions = mergeSessions(states, filter),
        unread = states.values.flatMap { it.unread.entries }.associate { it.toPair() },
        marks = states.values.flatMap { it.marks.entries }.associate { it.toPair() },
        connection = combinedConnection,
        terminalAllowed = states.values.any { it.terminalAllowed },
        error = null
    )
    val conversationState = selectedOrigin?.let { states.getValue(it) }
    val state = conversationState ?: mergedFrom(actionOrigin)
    val sessionsStateWide = mergedFrom(listOrigin)
    val composer by controller.messages.state.collectAsStateWithLifecycle()
    val liveCall = LiveCall.current
    val callKey = liveCall?.item?.key
    var previousCall by remember { mutableStateOf(callKey) }
    LaunchedEffect(callKey) {
        val ended = previousCall
        previousCall = callKey
        if (ended != null && ended != callKey) {
            val messages = controllers[ended.origin]?.messages
            if (messages?.state?.value?.key == ended) messages.open(ended)
        }
    }
    val requestState = notificationRequest?.let { states[it.first.origin] }
    LaunchedEffect(notificationRequest, requestState?.snapshotReady, requestState?.selected, needsLogin) {
        val (key, requestId) = notificationRequest ?: return@LaunchedEffect
        if (requestState == null || key.origin in needsLogin) notificationRequest = null
        else if (requestState.snapshotReady && requestState.selected?.key == key) {
            permissionSession = notificationPermission(requestState.selected, key, requestId)
            notificationRequest = null
        }
    }
    val permissionState = permissionSession?.let { states[it.key.origin] } ?: state
    val permissionLive = permissionSession?.let { requested -> permissionState.sessions.find { it.key == requested.key && it.permissionId == requested.permissionId } }
    var permissionHasDraft by remember(permissionSession?.permissionId) { mutableStateOf(false) }
    LaunchedEffect(permissionSession, permissionLive, permissionState.connection, permissionState.snapshotReady, permissionHasDraft) {
        if (permissionSession != null && permissionLive == null && permissionState.connection == "connected" && permissionState.snapshotReady && !permissionHasDraft) {
            permissionSession = null
        }
    }
    permissionSession?.let { requested ->
        PermissionSheet(
            apis.getValue(requested.key.origin),
            permissionLive ?: requested,
            permissionState.permissionsAllowed,
            permissionState.connection == "connected",
            { onUnauthorized(requested.key.origin) },
            onDraftAnswersChanged = { permissionHasDraft = it },
            idempotencySupported = permissionState.idempotency,
        ) { permissionSession = null }
    }
    val composerKey by remember(controller) { controller.messages.state.map { it.key }.distinctUntilChanged() }
        .collectAsState(controller.messages.state.value.key)
    val picker = rememberSessionAttachmentPicker(composerKey, { controller.messages.select(it) })
    val selected = state.selected
    val catalogCache = remember(apis) { mutableStateMapOf<Pair<String, String>, ModelCatalog>() }
    val catalogKey = selected?.modelCatalog?.let { selected.key.origin to it }
    val catalog = catalogKey?.let { catalogCache[it] }
    var catalogMenu by remember(selected?.key) { mutableStateOf(false) }
    var catalogRetry by remember(selected?.key, selected?.modelCatalog) { mutableIntStateOf(0) }
    var catalogError by remember(selected?.key, selected?.modelCatalog) { mutableStateOf(false) }
    val catalogNeeded = !settingsOpen && state.connection == "connected" && selected?.agentId != null && selected.modelCatalog != null &&
        (catalogMenu || (modelShortcuts.any { it != null } && ompTools(selected.key.provider) && sessionControlsAvailable(selected, state)))
    LaunchedEffect(api, selected?.key, selected?.agentId, selected?.modelCatalog, catalogNeeded, catalogRetry) {
        val item = selected ?: return@LaunchedEffect
        val key = catalogKey ?: return@LaunchedEffect
        if (!catalogNeeded || catalogCache.containsKey(key)) return@LaunchedEffect
        catalogError = false
        try {
            val result = parseModelCatalog(api.request("/api/model-catalog?agent=${item.agentId!!.encodeURLParameter()}"))
            if (result.version == key.second) catalogCache[key] = result else catalogError = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            catalogError = true
        }
    }
    val availableModels = catalog?.models ?: selected?.models.orEmpty()
    val availablePrices = catalog?.prices ?: selected?.modelPrices.orEmpty()
    val availableIntelligence = catalog?.intelligence ?: selected?.modelIntelligence.orEmpty()
    var previousAgent by remember(selected?.key) { mutableStateOf(selected?.agentId) }
    LaunchedEffect(selected?.key, selected?.agentId) {
        val item = selected
        if (item != null && previousAgent == null && item.agentId != null) open(item)
        previousAgent = item?.agentId
    }
    var confirmNew by remember(selected?.key) { mutableStateOf(false) }
    var newTarget by remember { mutableStateOf<Pair<SessionKey, String>?>(null) }
    val newOriginState = newTarget?.first?.origin?.let(states::get)
    val newOriginComposer = newTarget?.first?.origin?.let { controllers[it]?.messages?.state?.value }
    LaunchedEffect(newOriginState?.sessions, newTarget, newOriginComposer?.controlError, newOriginComposer?.control?.status) {
        newTarget?.let { (previous, agentId) ->
            if (previous.origin !in apis || previous.origin in needsLogin || newOriginComposer?.controlError != null || newOriginComposer?.control?.status == "failed") newTarget = null
            else newSessionTarget(newOriginState?.sessions.orEmpty(), previous, agentId)?.let { target -> newTarget = null; open(target) }
        }
    }
    var menuExpanded by remember { mutableStateOf(false) }
    // Estado fora do `if`: voltar de uma conversa mantém a aba, a busca fixa acima da lista e a posição.
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var reloadingSessions by remember { mutableStateOf(false) }
    fun reloadSessions() {
        if (reloadingSessions || recentLoad.value.loading) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            reloadingSessions = true
            try {
                controllers.filterKeys { it !in needsLogin && (filter == null || filter == it) }
                    .values.map { async { it.reloadSessions() } }.awaitAll()
            } finally {
                reloadingSessions = false
            }
        }
    }
    var sessionTab by rememberSaveable { mutableIntStateOf(0) }
    val recent = sessionTab != 0
    val favoritesOnly = sessionTab == 2
    // Busca nos prompts e respostas (servidor): começa 300 ms depois da última tecla, na janela de Recentes de cada
    // servidor. O resultado vale só para a frase que o pediu; servidor antigo (404) ou sem terminal (403) não acha nada.
    var searchHits by remember { mutableStateOf<Pair<String, Map<SessionKey, SessionSearchHit>>>("" to emptyMap()) }
    val searchTerm = query.trim()
    val searchSteps = states.filter { (origin, s) -> origin !in needsLogin && origin in apis && s.terminalAllowed && (filter == null || origin == filter) }
        .mapValues { it.value.recentWindow?.requestedStep ?: 1 }
    LaunchedEffect(searchTerm, searchSteps) {
        if (searchTerm.length < SESSION_SEARCH_MIN) return@LaunchedEffect
        delay(300)
        val found = searchSteps.map { (origin, step) ->
            async {
                try { apis.getValue(origin).searchSessions(searchTerm, step) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { emptyList() }
            }
        }.awaitAll().flatten().associateBy { it.key }
        searchHits = searchTerm to found
    }
    val visibleHits = searchHits.second.takeIf { searchHits.first == searchTerm && searchTerm.isNotEmpty() }.orEmpty()
    // A busca fica acima da lista, oculta até uma puxada longa para baixo no topo.
    val sessionsList = rememberLazyListState()
    /** Conversa que estava no topo na última composição (sem ser estado: mudar não recompõe). */
    val sessionsTop = remember { arrayOfNulls<String>(1) }
    val sessionsTopSteps = remember(apis.keys) { mutableMapOf<String, Int>() }
    // O que a conversa mostra (tudo, só prompts ou sem ferramentas) e o modo de envio: cada sessão lembra os seus.
    // Cada valor guarda a sessão a que pertence: ao trocar de sessão, o valor da anterior não vale nem é salvo na nova.
    var viewFor by remember { mutableStateOf<Pair<SessionKey, String>?>(null) }
    var deliverFor by remember { mutableStateOf<Pair<SessionKey, String>?>(null) }
    val loaded = selected != null && viewFor?.first == selected.key && deliverFor?.first == selected.key
    val view = viewFor?.takeIf { it.first == selected?.key }?.second ?: "all"
    val deliverMode = deliverFor?.takeIf { it.first == selected?.key }?.second ?: "aside"
    SideEffect { controller.messages.deliverAs = deliverMode }
    LaunchedEffect(selected?.key) {
        val key = selected?.key ?: return@LaunchedEffect
        val savedView = store.sessionView(key)
        val savedDeliver = store.sessionDeliverAs(key)
        if (viewFor?.first != key) viewFor = key to savedView
        if (deliverFor?.first != key) deliverFor = key to savedDeliver
    }
    SideEffect { notificationSession.value = selected?.key?.takeUnless { settingsOpen } }
    DisposableEffect(Unit) { onDispose { notificationSession.value = null } }
    if (settingsOpen) {
        SettingsScreen(apis, store, onClose = { settingsOpen = false }, onLogin = { settingsOpen = false; onLogin(it) }, onLogout = { settingsOpen = false; onLogout(it) })
        return
    }
    PlatformBackHandler(enabled = selected != null && permissionSession == null && !menuExpanded) { controller.close() }
    var findOpen by remember(selected?.key) { mutableStateOf(false) }
    var findQuery by remember(selected?.key) { mutableStateOf("") }
    fun closeFind() { findOpen = false; findQuery = "" }
    val findEscape = Modifier.onPreviewKeyEvent {
        if (findOpen && it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
            closeFind()
            true
        } else false
    }
    // Bate-papo paralelo do agente aberto: some ao trocar de conversa (o controlador também fecha).
    var asideOpen by remember(selected?.key) { mutableStateOf(false) }
    // Desktop largo: painel fixo à direita da conversa, que segue a conversa aberta até ser fechado (Ctrl+J).
    // Só encaixa com 1000 dp: lista e conversa mantêm 360 dp cada e o painel, 280; abaixo disso usa a folha.
    val desktop = LocalDesktopWindow.current != null
    var wide by remember { mutableStateOf(false) }
    var asidePinned by remember { mutableStateOf(false) }
    val asideAgent = selected?.takeIf(::asideAvailable)?.agentId
    val asideDocked = desktop && wide && asidePinned && asideAgent != null
    LaunchedEffect(asideDocked, asideAgent) { if (asideDocked) controller.asides.open(asideAgent!!) else if (!asideOpen) controller.asides.close() }
    PlatformBackHandler(enabled = findOpen && !asideOpen && permissionSession == null) { closeFind() }
    var filesOpen by remember(listOrigin) { mutableStateOf(false) }
    var notesOpen by remember(listOrigin) { mutableStateOf(false) }
    // Links locais abrem a prévia quando o cliente oferece um visualizador.
    var linkDownload by remember(api.origin, selected?.key) { mutableStateOf<String?>(null) }
    val appUriHandler = LocalUriHandler.current
    val conversationUriHandler = remember(appUriHandler, api.origin, selected?.key) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (markdownLinkAction(uri) == LinkAction.DOWNLOAD) linkDownload = hostFilePath(uri.removeSurrounding("<", ">"))
                else appUriHandler.openUri(uri)
            }
        }
    }
    val fileDownloader = remember(api.origin, selected?.key) { { path: String -> linkDownload = path } }
    var deliveriesOpen by remember(api.origin, selected?.key) { mutableStateOf(false) }
    PlatformBackHandler(enabled = selected == null && searchOpen) { query = ""; searchOpen = false }
    val conversationMenu: @Composable (ScrollState, () -> Unit, @Composable () -> Unit) -> Unit = { scroll, close, dismissItem ->
        ConversationMenuContent(
            scroll = scroll,
            close = close,
            dismissItem = dismissItem,
            liveSession = selected,
            state = state,
            composer = composer,
            controller = controller,
            store = store,
            scope = scope,
            callKey = callKey,
            view = view,
            onViewChange = { key, value -> viewFor = key to value },
            deliverMode = deliverMode,
            onDeliverModeChange = { key, mode -> deliverFor = key to mode },
            loaded = loaded,
            catalog = catalog,
            catalogError = catalogError,
            onCatalogMenuChange = { catalogMenu = it },
            onCatalogRetry = { catalogRetry++ },
            availableModels = availableModels,
            availablePrices = availablePrices,
            availableIntelligence = availableIntelligence,
            modelOrderByPrice = modelOrderByPrice,
            onFindOpen = { findOpen = true },
            onDeliveriesOpen = { deliveriesOpen = true },
            onConfirmNew = { confirmNew = true },
            asideDockedAvailable = desktop && wide,
            onAsideOpen = { if (desktop && wide) asidePinned = true else asideOpen = true },
        )
    }
    val casts = apis.mapValues { (origin, server) ->
        key(server) {
            val local = states.getValue(origin)
            castActions(
                server, selected, origin == actionOrigin && (selected != null || filter != null || apis.size == 1),
                actionsAvailable(local, origin in needsLogin, local.selected?.permission == true),
                local.sessions.filter { it.agentId != null && it.key.origin == origin },
                local.snapshotReady && local.accounts.any { it.provider == "commandcode" },
                onUnauthorized = { onUnauthorized(origin) }, onPermission = { permissionSession = selected },
                resumeRequested = resumeRequest != null && resumeRequest == local.selected?.key,
                onResumeHandled = { resumeRequest = null }, onStarted = { open(it) }, menu = conversationMenu,
            )
        }
    }
    val cast = casts.getValue(actionOrigin)
    if (confirmNew && selected?.agentId != null) AlertDialog(
        onDismissRequest = { confirmNew = false },
        title = { Text(stringResource(Res.string.session_new)) },
        text = { Text(stringResource(Res.string.session_new_confirm)) },
        confirmButton = { TextButton(onClick = {
            confirmNew = false
            if (callKey != selected.key && canStartNewSession(selected, state, composer)) {
                if (selected.key.provider == "commandcode") cast.replaceSession(selected)
                else {
                    newTarget = selected.key to selected.agentId
                    controller.messages.newSession(selected.agentId, confirmed = true)
                }
            }
        }) { Text(stringResource(Res.string.confirm)) } },
        dismissButton = { TextButton(onClick = { confirmNew = false }) { Text(stringResource(Res.string.cancel)) } }
    )
    var showInfo by remember(selected?.key) { mutableStateOf(false) }
    if (showInfo && selected != null) SessionInfoSheet(api, selected, state.entries, state.truncated, onParent = { parent ->
        showInfo = false
        controller.openKey(parent)
    }) { showInfo = false }
    if (asideOpen && selected?.agentId != null) {
        CompositionLocalProvider(LocalUriHandler provides conversationUriHandler, LocalMarkdownFileDownload provides fileDownloader) {
            AsideSheet(controller.asides, api, selected.key.provider == "commandcode") { asideOpen = false; controller.asides.close() }
        }
    }
    if (filesOpen) FilesSheet(apis.getValue(listOrigin), downloadCenter(listOrigin), { onUnauthorized(listOrigin) }) { filesOpen = false }
    linkDownload?.let { path -> key(path) { LinkDownloadSheet(api, downloads, path, { onUnauthorized(api.origin) }) { linkDownload = null } } }
    if (deliveriesOpen && selected != null) DeliveriesSheet(api, selected, downloads, { onUnauthorized(api.origin) }) { deliveriesOpen = false }
    val listTopBar: @Composable (ReadingState) -> Unit = { barState ->
        SessionListTopBar(
            state = barState,
            searchOpen = searchOpen,
            onSearchToggle = {
                searchOpen = !searchOpen
                if (!searchOpen) query = ""
            },
            menuExpanded = menuExpanded,
            onMenuExpandedChange = { menuExpanded = it },
            liveCall = liveCall,
            controllers = controllers,
            states = states,
            needsLogin = needsLogin,
            reloadingSessions = reloadingSessions,
            recentPageLoading = recentPage.loading,
            onOpen = ::open,
            onReloadSessions = ::reloadSessions,
            onFilesOpen = { filesOpen = true },
            onNotesOpen = { notesOpen = true },
            onSettingsOpen = { settingsOpen = true },
            onLogin = onLogin,
        )
    }
    val conversationTopBar: @Composable (SessionItem, Boolean) -> Unit = { item, showBack ->
        ConversationTopBar(
            selected = item,
            showBack = showBack,
            api = api,
            state = state,
            composer = composer,
            controller = controller,
            callKey = callKey,
            modelShortcuts = modelShortcuts,
            awaitingCatalog = catalogKey != null && catalog == null && !catalogError,
            availableModels = availableModels,
            catalogError = catalogError,
            onCatalogRetry = { catalogRetry++ },
            onShowInfo = { showInfo = true },
            onConfirmNew = { confirmNew = true },
            dismissSelected = cast.dismissSelected,
            actions = { cast.actions() },
        )
    }
    val accounts = states.values.map { it.accounts }
    val weeklyQuotas = remember(accounts) { weeklyQuotas(accounts.flatten()) }
    val listContent: @Composable ColumnScope.(ReadingState, Boolean) -> Unit = { listState, highlight ->
        SessionListContent(
            state = listState,
            highlight = highlight,
            apis = apis,
            controllers = controllers,
            states = states,
            needsLogin = needsLogin,
            filter = filter,
            onFilterChange = { savedFilter = it },
            selected = selected,
            sessionTab = sessionTab,
            onSessionTabChange = { sessionTab = it },
            query = query,
            onQueryChange = { query = it },
            searchOpen = searchOpen,
            onSearchOpenChange = { searchOpen = it },
            visibleHits = visibleHits,
            sessionsList = sessionsList,
            sessionsTop = sessionsTop,
            sessionsTopSteps = sessionsTopSteps,
            recentPage = recentPage,
            recentFooter = recentFooter,
            reloadingSessions = reloadingSessions,
            liveCall = liveCall,
            callKey = callKey,
            scope = scope,
            onReloadSessions = ::reloadSessions,
            onLoadMoreRecent = ::loadMoreRecent,
            onOpen = ::open,
            onResumeRequest = { resumeRequest = it },
            onPermissionSession = { permissionSession = it },
            onLogin = onLogin,
            onUnauthorized = onUnauthorized,
            dismissItem = { session, close -> casts.getValue(session.key.origin).dismissFor(session, close) },
        )
    }
    val conversationContent: @Composable ColumnScope.(SessionItem, ReadingState) -> Unit = { item, convState ->
        ConversationContent(
            selected = item,
            state = convState,
            composer = composer,
            controller = controller,
            api = api,
            store = store,
            owner = owner,
            scope = scope,
            view = view,
            loaded = loaded,
            summarizeReplies = summarizeReplies,
            findOpen = findOpen,
            findQuery = findQuery,
            onFindQueryChange = { findQuery = it },
            onCloseFind = ::closeFind,
            conversationVisible = !asideOpen && !filesOpen && linkDownload == null && !deliveriesOpen && !showInfo && permissionSession == null,
            conversationUriHandler = conversationUriHandler,
            fileDownloader = fileDownloader,
            loginRequired = item.key.origin in needsLogin,
            pickerOpen = picker.open,
            onAttach = { picker.pick(item.key) },
            onPermissionSession = { permissionSession = it },
            onUnauthorized = { onUnauthorized(item.key.origin) },
        )
    }
    if (notesOpen) {
        val notesApi = apis.getValue(listOrigin)
        NotesScreen(notesApi, states[listOrigin]?.notesRevision, liveActive = liveCall != null, onUnauthorized = { onUnauthorized(listOrigin) }) { notesOpen = false }
        return
    }
    val showListFab = cast.fabVisible && (selected != null || filter != null || apis.size == 1)
    val listFabs: @Composable () -> Unit = {
        NotesFab(apis.getValue(listOrigin), liveActive = liveCall != null, onOpen = { notesOpen = true },
            onUnauthorized = { onUnauthorized(listOrigin) }) { if (showListFab) cast.fab() }
    }
    BoxWithConstraints {
    SideEffect { wide = maxWidth >= 1000.dp }
    // Largura fixa de 380 dp; entre 1000 e 1100 dp de janela encolhe para a conversa manter 360.
    val asideWidth = (maxWidth - 720.dp).coerceIn(280.dp, 380.dp)
    PlatformShortcut(KeyShortcut.Aside, enabled = asideAgent != null) {
        when {
            maxWidth >= 1000.dp -> asidePinned = !asidePinned
            asideOpen -> { asideOpen = false; controller.asides.close() }
            else -> { controller.asides.open(asideAgent!!); asideOpen = true }
        }
    }
    if (maxWidth >= 840.dp) {
        PlatformShortcut(KeyShortcut.Search, enabled = true) { searchOpen = true }
        Row(Modifier.fillMaxSize()) {
            Scaffold(Modifier.width(360.dp).fillMaxHeight(), topBar = { listTopBar(sessionsStateWide) },
                bottomBar = { WeeklyQuotaFooter(weeklyQuotas) },
                floatingActionButton = listFabs) { padding ->
                Column(Modifier.fillMaxSize().padding(padding).background(MaterialTheme.colorScheme.background).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listContent(sessionsStateWide, true)
                }
            }
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (selected == null) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Text(stringResource(Res.string.select_conversation), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                }
            } else {
                Scaffold(Modifier.weight(1f).fillMaxHeight(), topBar = { conversationTopBar(selected, false) }) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                        Column(Modifier.fillMaxSize().then(findEscape).imePadding().background(if (MaterialTheme.colorScheme.background.luminance() < 0.5f) MaterialTheme.colorScheme.surfaceContainerLowest else MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            conversationContent(selected, conversationState!!)
                        }
                    }
                }
                if (asideDocked) {
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    CompositionLocalProvider(LocalUriHandler provides conversationUriHandler, LocalMarkdownFileDownload provides fileDownloader) {
                        AsidePane(controller.asides, api, selected?.key?.provider == "commandcode", Modifier.width(asideWidth).fillMaxHeight()) { asidePinned = false }
                    }
                }
            }
        }
    } else {
    Scaffold(
        bottomBar = { if (selected == null) WeeklyQuotaFooter(weeklyQuotas) },
        floatingActionButton = { if (selected == null) listFabs() }, topBar = {
        if (selected == null) listTopBar(state) else conversationTopBar(selected, true)
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).then(findEscape).imePadding().background(if (selected == null) MaterialTheme.colorScheme.background else if (MaterialTheme.colorScheme.background.luminance() < 0.5f) MaterialTheme.colorScheme.surfaceContainerLowest else MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (selected == null) {
                state.error?.let { error -> Text(stringResource(readingErrorResource(error)), color = MaterialTheme.colorScheme.error) }
                listContent(state, false)
            } else conversationContent(selected, state)
        }
    }
    }
    Column(
        Modifier.fillMaxWidth().statusBarsPadding()
            .padding(
                start = if (maxWidth >= 840.dp) 372.dp else 12.dp,
                end = 12.dp,
                top = if (maxWidth < 840.dp && selected == null) 124.dp else 72.dp,
            )
            .wrapContentWidth().widthIn(max = 480.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        casts.forEach { (origin, actions) -> key(origin) { actions.status() } }
    }
    }
}

@Composable
private fun statusLabel(value: String?): String? = when (value?.lowercase()) {
    "idle" -> stringResource(Res.string.status_idle)
    "working", "busy", "running" -> stringResource(Res.string.status_working)
    "waiting" -> stringResource(Res.string.status_waiting)
    "offline", "closed", "stopped" -> stringResource(Res.string.status_closed)
    else -> null
}

internal fun nextStatusMinute(now: Long, since: Long): Long = 60_000 - (now - since).mod(60_000L)

/** Quadros do spinner, os mesmos do rodapé do terminal na web (client/src/ui/terminal.ts). */
private val SPINNER = listOf("·", "✢", "✳", "✶", "✻", "✽", "✻", "✶", "✳", "✢")
private val CODEX_SPINNER = listOf("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏")

/**
 * Linha de estado enquanto o agente trabalha, como o rodapé do terminal na web: spinner, atividade e cronômetro.
 * As cores vêm do MaterialTheme, então seguem o tema claro/escuro escolhido. Com as animações do sistema
 * desligadas, o símbolo fica parado e só o cronômetro anda.
 */
@Composable
internal fun StatusLine(session: SessionItem, modifier: Modifier = Modifier, compact: Boolean = false, onTextUpdate: ((Long) -> Unit)? = null) {
    val codex = session.key.provider == "codex"
    val frames = if (codex) CODEX_SPINNER else SPINNER
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val focused = LocalDesktopWindow.current?.isWindowFocused != false
    val animate = !compact && animationsEnabled() && lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val since = session.statusSince
    var now by remember(since, focused) { mutableLongStateOf(uiNowMillis()) }
    if (focused && (!compact || since != null)) LaunchedEffect(lifecycleOwner, compact, since) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = uiNowMillis()
                kotlinx.coroutines.delay(if (compact && since != null) nextStatusMinute(now, since) else 1000 - now % 1000)
            }
        }
    }
    SideEffect { onTextUpdate?.invoke(now) }
    val glyph = if (animate) frames[((now / 1000) % frames.size).toInt()] else if (compact || codex) "•" else "✻"
    val text = statusLineText(session.activity) ?: stringResource(Res.string.status_line_working)
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(glyph, Modifier.width(14.dp).clearAndSetSemantics { }, color = colors.primary, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        Text("$text…", Modifier.weight(1f, fill = false), color = colors.primary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (since != null) {
            val elapsed = (now - since).coerceAtLeast(0)
            val label = when {
                !compact -> stopwatch(elapsed)
                elapsed < 60_000 -> stringResource(Res.string.time_now)
                else -> stringResource(Res.string.time_minutes_short, elapsed / 60_000)
            }
            Text("($label)", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
        }
    }
}

/** Atividade sem as reticências do fim (a linha põe as dela); vazia vira null. */
internal fun statusLineText(activity: String?): String? = activity?.trim()?.replace(Regex("(?:…|\\.{1,3})$"), "")?.trim()?.takeIf { it.isNotEmpty() }

/** Cronômetro da linha de estado: "0:07", "12:31", "1:02:10". */
internal fun stopwatch(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    val h = total / 3600; val m = total % 3600 / 60; val s = total % 60
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}" else "$m:${s.toString().padStart(2, '0')}"
}

@Composable
internal fun relativeTime(timestamp: Long, short: Boolean = false): String {
    val minutes = ((uiNowMillis() - timestamp).coerceAtLeast(0) / 60_000)
    return when {
        minutes < 1 -> stringResource(Res.string.time_now)
        minutes < 60 -> stringResource(if (short) Res.string.time_minutes_short else Res.string.time_minutes, minutes)
        minutes < 1440 -> stringResource(if (short) Res.string.time_hours_short else Res.string.time_hours, minutes / 60)
        else -> stringResource(if (short) Res.string.time_days_short else Res.string.time_days, minutes / 1440)
    }
}

/** Respostas até este tamanho já cabem em poucas frases: ficam inteiras, sem pedir resumo. */
private const val SUMMARY_MIN_CHARS = 500
/** O servidor aceita até 32 Ki caracteres; o resumo de uma resposta maior olha só o começo dela. */
private const val SUMMARY_MAX_CHARS = 32 * 1024

// O base64 infla o tamanho da resposta e não deve entrar no resumo local nem no pedido ao modelo.
internal fun canSummarizeReply(entry: TerminalEntry): Boolean =
    entry.kind == "assistant" && entry.text.length > SUMMARY_MIN_CHARS &&
        !entry.text.contains("](data:image/", ignoreCase = true)

/** O começo sem modelo junta parágrafos até passar deste tamanho e corta neste outro. */
private const val BRIEF_MIN = 160
private const val BRIEF_MAX = 400
private val LIST_MARK = Regex("^([-*+]|\\d+[.)])\\s+")

/**
 * Com "Resumir respostas" desligado, a resposta longa mostra o começo em texto corrido, na hora e sem modelo: os
 * agentes respondem com a conclusão primeiro. Pula blocos de código, títulos e tabelas; começa no primeiro parágrafo
 * em prosa. Vazio quando não sobra texto (resposta só de código): fica a resposta inteira.
 */
internal fun replyBrief(text: String): String {
    val paragraphs = mutableListOf<List<String>>()
    var lines = mutableListOf<String>()
    var fence = false
    fun flush() { if (lines.isNotEmpty()) paragraphs += lines; lines = mutableListOf() }
    for (raw in text.lines()) {
        val line = withoutDirectiveMark(raw.trim())
        when {
            line.startsWith("```") -> { fence = !fence; flush() }
            fence -> {}
            line.isEmpty() -> flush()
            else -> lines += line
        }
    }
    flush()
    val start = paragraphs.indexOfFirst { it[0][0] !in "|#>" && !LIST_MARK.containsMatchIn(it[0]) }.coerceAtLeast(0)
    val out = StringBuilder()
    for (paragraph in paragraphs.drop(start)) {
        if (out.length >= BRIEF_MIN) break
        for (line in paragraph) {
            if (line[0] == '|' || line[0] == '#') continue
            val plain = line.removePrefix(">").trim().replace(LIST_MARK, "").replace("**", "").replace("`", "")
            if (plain.isNotBlank()) out.append(' ').append(plain)
        }
    }
    val brief = out.toString().trim()
    if (brief.length <= BRIEF_MAX) return brief
    val head = brief.take(BRIEF_MAX - 1)
    val space = head.lastIndexOf(' ')
    return (if (space > BRIEF_MAX * 0.6) head.take(space) else head).trimEnd(' ', ',', ';', ':', '.', '-') + "…"
}

/** Recolher no fim do conteúdo aberto: o cartão recolhido fica onde estava o botão, sem pular a leitura. */
@Composable
private fun CollapseAtEnd(keepPlace: (before: Float, now: () -> Float) -> Unit, headerY: () -> Float, collapse: () -> Unit) {
    var y by remember { mutableFloatStateOf(0f) }
    TextButton(onClick = { keepPlace(y, headerY); collapse() }, modifier = Modifier.onGloballyPositioned { y = it.positionInWindow().y }) {
        Icon(Icons.Default.ExpandLess, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(stringResource(Res.string.collapse), style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * Clique do mouse sobre texto selecionável dentro de um `clickable`. O `clickable` tomaria o foco ao apertar o botão, e
 * o SelectionContainer solta a seleção quando perde o foco: o botão para aqui, clicar chama [onClick] e arrastar
 * seleciona. Toque, teclado e acessibilidade ficam com o `clickable`.
 */
@Composable
private fun Modifier.clickThroughSelection(onClick: () -> Unit): Modifier {
    val click by rememberUpdatedState(onClick)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.type != PointerType.Mouse || !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            down.consume()
            var dragged = false
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) dragged = true
                if (!change.pressed) break
            }
            if (!dragged) click()
        }
    }
}

@Composable
internal fun EntryView(entry: TerminalEntry, results: Map<String?, List<TerminalEntry>>, count: Int = 1, tools: List<TerminalEntry> = emptyList(), recovered: Boolean = false, cachedSummary: String? = null, expanded: Boolean, onExpanded: (Boolean) -> Unit, summarize: (suspend (String) -> String)? = null, api: HabblaudApi, find: FindRowRender? = null, keepPlace: (before: Float, now: () -> Float) -> Unit = { _, _ -> }) {
    var headerY by remember { mutableFloatStateOf(0f) }
    val clipboard = LocalClipboardManager.current
    if (entry.kind == "system") {
        // Resposta cortada pelo provedor e retomada logo depois: o texto que veio fica na bolha acima; aqui só um aviso discreto.
        val text = if (recovered) stringResource(Res.string.response_interrupted) else entry.text
        val content = listOfNotNull(text, entry.at?.let(::entryTime)).joinToString(" · ")
        val color = if (recovered) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
        SelectionContainer { SelectionCopyHook();
            FindMarkedText(AnnotatedString(content), find, 0, Modifier.fillMaxWidth().padding(8.dp), text.length) { marked, modifier, layout ->
                Text(marked, modifier, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = color, onTextLayout = layout)
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (entry.kind == "user") Arrangement.End else Arrangement.Start) {
        val groupLabel = when (entry.kind) {
            "thinking" -> Res.string.thinking
            "advisor" -> Res.string.role_advisor
            "tool" -> Res.string.tools
            else -> null
        }
        val isGroup = groupLabel != null
        Surface(
            modifier = Modifier.fillMaxWidth(0.85f),
            shape = RoundedCornerShape(if (isGroup) 12.dp else 16.dp),
            color = if (isGroup) Color.Transparent else if (entry.kind == "user") MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
            border = if (isGroup) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        ) {
            Column(if (isGroup) Modifier.padding(horizontal = 12.dp, vertical = 8.dp) else Modifier.padding(12.dp)) {
                if (groupLabel != null) {
                    val label = "${stringResource(groupLabel)} ($count)"
                    val action = stringResource(if (expanded) Res.string.collapse else Res.string.expand)
                    // Hora do último evento do grupo no cabeçalho (nas ferramentas, o último resultado também conta): dá
                    // para ver, sem expandir, se o agente segue trabalhando ou parou.
                    val last = if (entry.kind == "tool") (tools.mapNotNull { it.at } + tools.flatMap { results[it.id].orEmpty() }.mapNotNull { it.at }).maxOrNull() ?: entry.at else entry.at
                    Row(Modifier.fillMaxWidth().onGloballyPositioned { headerY = it.positionInWindow().y }.clickable(onClickLabel = action, role = Role.Button) { val before = headerY; keepPlace(before) { headerY }; onExpanded(!expanded) }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (entry.kind == "tool") Icons.Default.Build else Icons.Outlined.Psychology, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val failed = tools.count { tool -> results[tool.id].orEmpty().any { it.error } }
                        if (failed > 0) Text(pluralStringResource(Res.plurals.tools_failed, failed, failed), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        last?.let { Text(entryTime(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (expanded) SelectionContainer(Modifier.padding(top = 8.dp)) { SelectionCopyHook();
                        if (entry.kind != "tool") ThoughtText(entry.text, api)
                        // As ferramentas do turno, na ordem em que rodaram.
                        else Column { tools.forEach { tool -> key(tool.id) { ToolItem(tool, results[tool.id].orEmpty(), keepPlace) } } }
                    }
                    if (expanded) CollapseAtEnd(keepPlace, { headerY }) { onExpanded(false) }
                } else {
                    // Resposta longa com "Resumir respostas" ligado: mostra o resumo; tocar alterna com a resposta completa.
                    // Desligado: mostra o começo dela (replyBrief), sem modelo. Sem nenhum dos dois (curta, servidor
                    // recusou ou falhou, resposta só de código), fica a resposta completa como sempre.
                    val key = summaryKey(entry)
                    val eligible = remember(entry.kind, entry.text) { canSummarizeReply(entry) }
                    val wantsSummary = summarize != null && eligible
                    var summary by remember(key) { mutableStateOf(cachedSummary) }
                    var summaryFailed by remember(key) { mutableStateOf(false) }
                    if (wantsSummary && summary == null && !summaryFailed) LaunchedEffect(key) {
                        try { summary = summarize!!(entry.text.take(SUMMARY_MAX_CHARS)) }
                        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; summaryFailed = true }
                    }
                    val brief = remember(entry.text, eligible, summarize == null) {
                        if (eligible && summarize == null) replyBrief(entry.text).ifEmpty { null } else null
                    }
                    val summarized = wantsSummary && !summaryFailed || brief != null
                    // Desligado vale mesmo onde o modelo já tinha resumido: o resumo guardado não volta.
                    val shown = brief ?: summary
                    if (summarized && !expanded) {
                        val expand = { val before = headerY; keepPlace(before) { headerY }; onExpanded(true) }
                        Column(Modifier.fillMaxWidth().onGloballyPositioned { headerY = it.positionInWindow().y }.clickable(onClick = expand), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (shown == null) Text(stringResource(Res.string.summary_loading), style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else {
                                SelectionContainer(Modifier.clickThroughSelection(expand)) { SelectionCopyHook(); Text(shown, color = MaterialTheme.colorScheme.onSurface) }
                                Text(stringResource(Res.string.summary_label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    } else {
                        if (summarized) Text(stringResource(Res.string.summary_collapse), Modifier.onGloballyPositioned { headerY = it.positionInWindow().y }.clickable { val before = headerY; keepPlace(before) { headerY }; onExpanded(false) }.padding(bottom = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        SelectionContainer { SelectionCopyHook();
                            // retainState: reprocessar o texto mantém a resposta desenhada. Sem isso, cada recomposição
                            // voltava a resposta ao estado "carregando" (poucas linhas) por um quadro, e a lista invertida
                            // pulava milhares de pixels.
                            val markdown = rememberMarkdownState(remember(entry.text) { chatMarkdown(entry.text) }, retainState = true, flavour = chatFlavour)
                            // Fora da busca, os componentes são os mesmos entre recomposições: o Markdown é pulado, como antes.
                            val plainComponents = remember(api) { conversationMarkdownComponents(api, null) }
                            CompositionLocalProvider(LocalKeepPlace provides keepPlace) {
                                Markdown(
                                    markdown,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = markdownColor(text = if (entry.kind == "user") MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface),
                                    typography = chatMarkdownTypography(),
                                    annotator = if (find != null) conversationMarkdownAnnotator else defaultMarkdownAnnotator,
                                    components = if (find != null) conversationMarkdownComponents(api, find) else plainComponents,
                                )
                            }
                        }
                        MarkdownImages(entry.text, api)
                        if (entry.truncated) Text(stringResource(Res.string.result_truncated))
                        if (summarized) CollapseAtEnd(keepPlace, { headerY }) { onExpanded(false) }
                    }
                }
                // Pensamento, advisor e ferramentas já mostram a hora no cabeçalho.
                if (!isGroup) Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { clipboard.setText(AnnotatedString(entry.text)) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ContentCopy, contentDescription = stringResource(Res.string.copy), modifier = Modifier.size(16.dp))
                    }
                    entry.at?.let { Text(entryTime(it), style = MaterialTheme.typography.labelSmall, color = (if (entry.kind == "user") MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.7f)) }
                }
            }
        }
    }
}

/** Uma linha da conversa. Nos grupos do turno: quantas entradas juntou e, no das ferramentas, quais. */
internal data class EntryRow(val entry: TerminalEntry, val count: Int = 1, val tools: List<TerminalEntry> = emptyList())

/**
 * Os pensamentos de um turno (até a próxima mensagem sua) viram uma linha só, no lugar do primeiro, com a contagem;
 * ao expandir, mostra o texto de todos. Os comentários do advisor e as ferramentas têm seus próprios grupos.
 * As ferramentas aparecem com seus resultados. Os transcripts intercalam esses eventos, então juntar só os seguidos
 * não basta. O resultado de uma ferramenta da lista não vira linha: aparece dentro do grupo (uma linha vazia ainda
 * ganharia o espaçamento da lista e espalharia as mensagens). Resultado sem a ferramenta na lista continua sozinho.
 */
internal fun groupTurn(entries: List<TerminalEntry>): List<EntryRow> {
    val toolIds = entries.filter { it.kind == "tool" }.mapTo(HashSet()) { it.id }
    val rows = mutableListOf<EntryRow?>()
    class Group(val first: TerminalEntry, val index: Int) {
        var count = 1
        var at = first.at
        val text = if (first.kind != "tool") StringBuilder().apply {
            if (first.text.isNotBlank()) append(first.text)
        } else null
        val tools = if (first.kind == "tool") mutableListOf(first) else null

        fun add(entry: TerminalEntry) {
            count++
            at = entry.at ?: at
            if (text != null && entry.text.isNotBlank()) {
                if (text.isNotEmpty()) text.append("\n\n---\n\n")
                text.append(entry.text)
            }
            tools?.add(entry)
        }

        fun finish() {
            val entry = if (count == 1) first else first.copy(text = text?.toString() ?: first.text, at = at)
            rows[index] = EntryRow(entry, count, tools ?: emptyList())
        }
    }
    var thinking: Group? = null
    var advisor: Group? = null
    var tools: Group? = null
    for (entry in entries) {
        if (entry.kind == "result" && entry.toolUseId in toolIds) continue
        if (entry.kind == "user") {
            thinking?.finish()
            advisor?.finish()
            tools?.finish()
            thinking = null
            advisor = null
            tools = null
        }
        when (entry.kind) {
            "thinking", "advisor" -> {
                val group = if (entry.kind == "thinking") thinking else advisor
                if (group != null) group.add(entry) else {
                    val newGroup = Group(entry, rows.size)
                    if (entry.kind == "thinking") thinking = newGroup else advisor = newGroup
                    rows.add(null)
                }
            }
            "tool" -> {
                val group = tools
                if (group != null) group.add(entry) else {
                    tools = Group(entry, rows.size)
                    rows.add(null)
                }
            }
            else -> rows.add(EntryRow(entry))
        }
    }
    thinking?.finish()
    advisor?.finish()
    tools?.finish()
    return rows.requireNoNulls()
}

/** "14:05" hoje; "02/11 14:05" em outro dia, no fuso do aparelho. */
internal fun entryTime(at: Long, now: Long = uiNowMillis()): String {
    return platformEntryTime(at, now)
}

/** Filtro da conversa: "prompts" = suas mensagens e as respostas do agente; "no_tools" = tudo menos ferramentas e resultados. */
internal fun visibleEntries(entries: List<TerminalEntry>, view: String): List<TerminalEntry> = entries.filter { entry ->
    when (view) {
        "prompts" -> entry.kind == "user" || entry.kind == "assistant"
        "no_tools" -> entry.kind != "tool" && entry.kind != "result"
        else -> true
    }
}

/**
 * Erros de resposta (`<id>:err`) seguidos de mais trabalho do agente no mesmo turno: a conexão com o provedor caiu
 * e o omp continuou. Erro sem continuação até a próxima mensagem sua não entra (esse fica visível como erro).
 */
internal fun recoveredErrors(entries: List<TerminalEntry>): Set<String> {
    val recovered = mutableSetOf<String>()
    var pending = mutableListOf<String>()
    for (entry in entries) when {
        entry.kind == "user" -> pending = mutableListOf()
        entry.kind == "system" && entry.id.endsWith(":err") -> pending += entry.id
        entry.kind in setOf("assistant", "tool", "thinking") -> { recovered += pending; pending = mutableListOf() }
    }
    return recovered
}

internal fun compactTokens(tokens: Long): String {
    if (tokens < 1_000) return tokens.toString()
    val divisor = if (tokens < 1_000_000) 100 else 100_000
    val tenths = tokens / divisor + if (tokens % divisor >= divisor / 2) 1 else 0
    val decimal = tenths % 10
    val suffix = if (divisor == 100) "k" else "M"
    return if (decimal == 0L) "${tenths / 10} $suffix" else "${tenths / 10},$decimal $suffix"
}

internal fun compactBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = "KMGTPE"
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val tenths = (value * 10).roundToInt()
    val decimal = tenths % 10
    return if (decimal == 0) "${tenths / 10} ${units[unit]}B" else "${tenths / 10},$decimal ${units[unit]}B"
}

internal fun usageCostDecimal(usd: Double): String {
    val cents = (usd * 100).roundToLong()
    return "${cents / 100},${(cents % 100).toString().padStart(2, '0')}"
}

/** Informações da sessão: snapshot ao vivo ou histórico enriquecido pelo resumo do transcript. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionInfoSheet(api: HabblaudApi, session: SessionItem, entries: List<TerminalEntry>, truncated: Boolean, onParent: (SessionKey) -> Unit, onClose: () -> Unit) {
    val closed = session.agentId == null
    var summary by remember(api, session.key, closed) { mutableStateOf<SessionSummary?>(null) }
    // Aberta no omp, o resumo só traz os subagentes que já saíram do snapshot; relido quando o grupo ativo muda.
    val wantsSubagents = !closed && !session.sub && session.key.provider == "omp"
    val activeSubagents = session.subagents.map { it.id }
    if (closed || wantsSubagents) LaunchedEffect(api, session.key, if (wantsSubagents) activeSubagents else null) {
        try {
            summary = api.sessionSummary(session.key)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }
    val details = summary?.takeIf { closed }
    val title = details?.title ?: session.title
    val project = if (session.hasProjectBinding) session.project ?: details?.project else details?.project ?: session.project
    val startedAt = details?.firstAt ?: session.startedAt
    val lastAt = details?.lastAt ?: session.lastAt
    val model = details?.model ?: session.model
    val thinking = details?.thinking ?: session.thinking
    val thinkingText = thinking?.takeIf { it.isNotBlank() }?.let { thinkingLabel(it) }
        ?: if (session.key.provider == "commandcode") stringResource(Res.string.thinking_model_default) else null
    val contextTokens = details?.contextTokens ?: session.contextTokens
    val contextWindow = details?.contextWindow ?: session.contextWindow
    val gitBranch = details?.gitBranch ?: session.gitBranch
    val owner = LocalLifecycleOwner.current
    var now by remember { mutableLongStateOf(uiNowMillis()) }
    if (!closed && LocalDesktopWindow.current?.isWindowFocused != false) LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = uiNowMillis()
                kotlinx.coroutines.delay(1000 - now % 1000)
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CharacterAvatar(api, session, 72.dp)
                Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val subtitle = listOfNotNull(session.characterName?.takeIf { it != title }, project?.substringAfterLast('/')).joinToString(" · ")
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val state = if (closed) stringResource(Res.string.info_closed) else statusLabel(session.status) ?: stringResource(Res.string.info_open)
                Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(state, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
            InfoSection(Res.string.info_status_section) {
                session.role?.takeIf { it.isNotBlank() }?.let { InfoLine(Res.string.info_role, it) }
                session.task?.takeIf { it.isNotBlank() }?.let { InfoLine(Res.string.info_task, it) }
                val state = if (closed) stringResource(Res.string.info_closed) else statusLabel(session.status) ?: session.status
                state?.let { InfoLine(Res.string.info_status, it) }
                if (!closed) session.statusSince?.let { InfoLine(Res.string.info_elapsed, stopwatch((now - it).coerceAtLeast(0))) }
                startedAt?.let { InfoLine(Res.string.info_started, remember(it) { platformDeadline(it) }) }
                val endedAt = lastAt.takeIf { closed }
                endedAt?.let { InfoLine(Res.string.info_ended, remember(it) { platformDeadline(it) }) }
                val durationEnd = if (closed) endedAt else now
                if (startedAt != null && durationEnd != null) {
                    InfoLine(Res.string.info_duration, stopwatch((durationEnd - startedAt).coerceAtLeast(0)))
                }
                session.activity?.takeIf { it.isNotBlank() }?.let { InfoLine(Res.string.info_activity, it) }
                if (!closed) lastAt?.let { InfoLine(Res.string.info_last_activity, relativeTime(it)) }
                InfoLine(Res.string.info_loaded, stringResource(Res.string.info_loaded_value, entries.count { it.kind == "user" }, entries.count { it.kind == "assistant" }) + if (truncated) " · " + stringResource(Res.string.info_partial) else "")
            }
            if (!model.isNullOrBlank() || thinkingText != null) InfoSection(Res.string.info_model_section) {
                model?.takeIf { it.isNotBlank() }?.let { InfoLine(Res.string.model_menu, it) }
                thinkingText?.let { InfoLine(Res.string.thinking_menu, it) }
            }
            val showContextBar = if (closed) contextWindow != null else reliableContext(session.key.provider, contextTokens, contextWindow)
            if (contextTokens != null && (closed || showContextBar)) InfoSection(Res.string.info_context_section) {
                val used = compactTokens(contextTokens)
                if (showContextBar && contextWindow != null) {
                    val fraction = (contextTokens.toFloat() / contextWindow).coerceIn(0f, 1f)
                    InfoLine(Res.string.info_context, "$used / ${compactTokens(contextWindow)} · ${(fraction * 100).toInt()}%")
                    val parts = session.contextParts.takeIf { details?.contextTokens == null }
                    if (parts == null) {
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), drawStopIndicator = {})
                    } else {
                        ContextBreakdown(parts, contextWindow, fraction)
                    }
                } else {
                    InfoLine(Res.string.info_context, used)
                }
            }
            // Ativos vêm do snapshot (valor ao vivo); os que já terminaram, do resumo do transcript de cada um (omp).
            val active = if (session.sub) emptyList() else session.subagents.filter { it.contextTokens != null }
            val activeIds = session.subagents.mapNotNull { it.sessionId }.toSet()
            val activeNames = session.subagents.map { it.name }.toSet()
            val finished = if (session.sub) emptyList() else summary?.subagents.orEmpty()
                .filter { it.contextTokens != null && (it.sessionId?.let { id -> id !in activeIds } ?: (it.name !in activeNames)) }
                .sortedByDescending { it.lastAt ?: 0L }
            if (active.isNotEmpty() || finished.isNotEmpty()) InfoSection(Res.string.info_subagents_context_section) {
                for (sub in active) SubagentContext(
                    if (sub.advisor) stringResource(Res.string.advisor_name, sub.name) else sub.name,
                    sub.contextTokens ?: continue, sub.contextWindow?.takeIf { reliableContext(session.key.provider, sub.contextTokens, it) }, null,
                )
                for (sub in finished) SubagentContext(
                    stringResource(Res.string.subagent_finished, sub.name), sub.contextTokens ?: continue, sub.contextWindow, sub.model,
                )
            }
            val stats = details?.stats ?: session.stats
            if (stats != null && stats.hasUsage(includeSubagents = !session.sub)) InfoSection(Res.string.info_usage_section) {
                stats.tokensIn?.let { InfoLine(Res.string.info_tokens_in, compactTokens(it)) }
                stats.tokensOut?.let { InfoLine(Res.string.info_tokens_out, compactTokens(it)) }
                stats.costUSD?.let { InfoLine(Res.string.info_cost, stringResource(Res.string.info_cost_value, usageCostDecimal(it))) }
                stats.toolCalls?.let { InfoLine(Res.string.info_tool_calls, it.toString()) }
                if (stats.linesAdded != null || stats.linesRemoved != null) {
                    InfoLine(Res.string.info_lines, "+${stats.linesAdded ?: 0} −${stats.linesRemoved ?: 0}")
                }
                if (!session.sub) stats.subagents?.let { InfoLine(Res.string.info_subagents_spawned, it.toString()) }
            }
            val tasks = details?.tasks?.takeIf { it.isNotEmpty() } ?: session.tasks
            if (tasks.isNotEmpty()) SessionTasksSection(tasks)
            InfoSection(Res.string.info_technical_section) {
                project?.takeIf { it.isNotBlank() }?.let { InfoLine(Res.string.info_project, it, copyable = true) }
                gitBranch?.takeIf { it.isNotBlank() }?.let { InfoLine(Res.string.info_branch, it, copyable = true) }
                InfoLine(Res.string.info_provider, session.key.provider, copyable = true)
                InfoLine(Res.string.info_account, session.key.account, copyable = true)
                session.parentKey?.let { parent ->
                    InfoLine(Res.string.info_parent, parent.sessionId, copyable = true, onClick = { onParent(parent) })
                }
                session.agentId?.let { InfoLine(Res.string.info_agent, it, copyable = true) }
                val id = if (session.sub) session.serverSessionId else session.key.sessionId
                id?.takeIf { it.isNotBlank() }?.let { InfoLine(Res.string.info_session, it, copyable = true) }
                if (closed) (details?.size ?: session.transcriptSize)?.let { InfoLine(Res.string.info_size, compactBytes(it)) }
                InfoLine(Res.string.info_server, session.key.origin, copyable = true)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContextBreakdown(parts: ContextParts, window: Long, fraction: Float) {
    val scheme = MaterialTheme.colorScheme
    // Cores fixas de matizes separados: as do tema (primária, terciária, erro, alerta) ficavam parecidas entre si e
    // faziam ferramentas e raciocínio parecerem erro. Variante clara no tema escuro.
    val dark = scheme.background.luminance() < 0.5f
    fun tone(light: Long, onDark: Long) = Color(if (dark) onDark else light)
    val segments = remember(parts, dark) {
        listOf(
            Triple(parts.system, tone(0xFF757575, 0xFFA8A8A8), Res.string.context_part_system),
            Triple(parts.user, tone(0xFF1565C0, 0xFF64B5F6), Res.string.context_part_user),
            Triple(parts.assistant, tone(0xFF2E7D32, 0xFF81C784), Res.string.context_part_assistant),
            Triple(parts.thinking, tone(0xFF7B1FA2, 0xFFCE93D8), Res.string.context_part_thinking),
            Triple(parts.tools, tone(0xFFE65100, 0xFFFFB74D), Res.string.context_part_tools),
        ).filter { (tokens) -> tokens > 0 }
    }
    Canvas(
        Modifier.fillMaxWidth().height(6.dp).progressSemantics(fraction)
            .clip(CircleShape).background(scheme.surfaceVariant)
    ) {
        var start = 0f
        for ((tokens, color) in segments) {
            val end = (start + (tokens.toDouble() / window * size.width).toFloat()).coerceAtMost(size.width)
            drawRect(color, topLeft = Offset(start, 0f), size = Size(end - start, size.height))
            if (end >= size.width) break
            start = end
        }
    }
    if (segments.isNotEmpty()) FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((tokens, color, label) in segments) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(8.dp).background(color, CircleShape))
                Text("${stringResource(label)} · ${compactTokens(tokens)}", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** Nome e contagem empilhados: lado a lado, nome longo ou fonte grande escondia a contagem. */
@Composable
private fun SubagentContext(name: String, tokens: Long, window: Long?, model: String?) {
    val fraction = window?.let { (tokens.toFloat() / it).coerceIn(0f, 1f) }
    val count = if (window == null || fraction == null) compactTokens(tokens)
        else "${compactTokens(tokens)} / ${compactTokens(window)} · ${(fraction * 100).toInt()}%"
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(listOfNotNull(count, model?.let(::shortModel)).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), drawStopIndicator = {})
    }
}

@Composable
private fun SessionTasksSection(tasks: List<AgentTask>) {
    val progress = remember(tasks) { taskProgress(tasks) }
    val phases = remember(tasks) { taskPhases(tasks) }
    InfoSection(Res.string.tasks_title, Modifier.testTag("tasks-section")) {
        val done = progress?.done ?: 0
        val total = progress?.total ?: 0
        val fraction = if (total == 0) 0f else done.toFloat() / total
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(Res.string.tasks_progress_summary, done, total), style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), drawStopIndicator = {})
        }
        for (phase in phases) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                phase.name?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                for (task in phase.tasks) SessionTaskRow(task)
            }
        }
    }
}

@Composable
internal fun SessionTaskRow(task: AgentTask) {
    val colors = MaterialTheme.colorScheme
    val marker: String
    val state: StringResource
    val color: Color
    when (task.status) {
        TaskStatus.PENDING -> { marker = "○"; state = Res.string.tasks_state_pending; color = colors.onSurface }
        TaskStatus.IN_PROGRESS -> { marker = "◐"; state = Res.string.tasks_state_in_progress; color = colors.primary }
        TaskStatus.COMPLETED -> { marker = "✓"; state = Res.string.tasks_state_completed; color = colors.onSurfaceVariant }
        TaskStatus.ABANDONED -> { marker = "–"; state = Res.string.tasks_state_abandoned; color = colors.onSurfaceVariant }
    }
    val stateLabel = stringResource(state)
    Row(
        Modifier.fillMaxWidth().testTag("task:${task.id}").semantics(mergeDescendants = true) { stateDescription = stateLabel },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(marker, Modifier.width(16.dp).clearAndSetSemantics { }, color = color, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        Text(task.displayTitle, Modifier.weight(1f), color = color, style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (task.status == TaskStatus.IN_PROGRESS) FontWeight.SemiBold else null,
            textDecoration = if (task.status == TaskStatus.ABANDONED) TextDecoration.LineThrough else null)
    }
}

@Composable
private fun InfoSection(title: StringResource, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

/** Rótulo à esquerda, valor à direita, numa linha. */
@Composable
private fun InfoLine(label: StringResource, value: String, copyable: Boolean = false, onClick: (() -> Unit)? = null) {
    if (value.isBlank()) return
    val clipboard = LocalClipboardManager.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer(Modifier.weight(1f)) { SelectionCopyHook();
            Text(value, Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)),
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End,
                color = if (onClick == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary)
        }
        if (copyable) IconButton(onClick = { clipboard.setText(AnnotatedString(value)) }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Default.ContentCopy, contentDescription = stringResource(Res.string.copy) + " " + stringResource(label), modifier = Modifier.size(18.dp))
        }
    }
}

/** Cópia de OMP_THINKING_LEVELS em shared/messages.ts: o servidor recusa qualquer outro valor. */
internal val THINKING_LEVELS = listOf("off", "minimal", "low", "medium", "high", "xhigh", "max")
/** Cópia de COMMANDCODE_EFFORT_LEVELS em shared/commandcode-events.ts. */
internal val COMMANDCODE_THINKING_LEVELS = listOf("off", "low", "medium", "high", "xhigh", "max")

/** Modelo sem provedor nem fornecedor: "anthropic/claude-opus-5-5" vira "opus-5-5"; "openai/gpt-5.5" vira "5.5". */
internal fun shortModel(model: String): String =
    model.substringAfterLast('/').replace(Regex("^(claude|gpt|gemini|grok|glm|kimi|qwen|deepseek|mistral|llama)-", RegexOption.IGNORE_CASE), "")

@Composable
internal fun thinkingLabel(level: String): String = when (level) {
    "off" -> stringResource(Res.string.thinking_off)
    "minimal" -> stringResource(Res.string.thinking_minimal)
    "low" -> stringResource(Res.string.thinking_low)
    "medium" -> stringResource(Res.string.thinking_medium)
    "high" -> stringResource(Res.string.thinking_high)
    "xhigh" -> stringResource(Res.string.thinking_xhigh)
    "max" -> stringResource(Res.string.thinking_max)
    else -> level
}

/** Campo em pílula preenchida, sem linha de foco: busca e (plano 061) mensagem. */
@Composable
internal fun pillFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent,
)

@Composable
internal fun chatMarkdownTypography() = markdownTypography(
    h1 = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    h2 = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    h3 = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    h4 = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    h5 = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
    h6 = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
    // Link clicável em azul sublinhado, como no navegador; no tema escuro, um azul claro que se lê no fundo.
    textLink = TextLinkStyles(SpanStyle(
        color = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFF8AB4F8) else Color(0xFF0000EE),
        textDecoration = TextDecoration.Underline,
    )),
)

@Composable
internal fun PredictionChoices(predictions: List<String>, onAccept: (String) -> Unit, visible: Boolean = true) {
    // O diálogo guarda as opções do momento em que abriu. Antes o estado era chaveado na lista e ficava
    // dentro do if de visibilidade: qualquer nova lista ou ocultação momentânea fechava o diálogo no mesmo quadro.
    var opened by remember { mutableStateOf<List<String>?>(null) }
    val title = stringResource(Res.string.prediction_title)
    val choices = predictions.take(4)
    if (visible) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { opened = choices }) { Text(title) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.forEach { text ->
                val description = stringResource(Res.string.prediction_chip, text)
                AssistChip(
                    onClick = { onAccept(text) },
                    label = { Text(text, Modifier.clearAndSetSemantics {}, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.widthIn(max = 240.dp).semantics { contentDescription = description },
                )
            }
        }
    }
    opened?.let { shown -> AlertDialog(
        onDismissRequest = { opened = null },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                shown.forEachIndexed { index, text ->
                    if (index > 0) HorizontalDivider()
                    Text(
                        text,
                        Modifier.fillMaxWidth().clickable(role = Role.Button) {
                            opened = null
                            onAccept(text)
                        }.heightIn(min = 48.dp).padding(vertical = 12.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { opened = null }) { Text(stringResource(Res.string.cancel)) } },
    ) }
}
