package br.com.xlinx.habblaud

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
private fun statusDotColor(connection: String?): Color = when (connection) {
    "reconnecting" -> warningColor()
    else -> connectionColor(connection)
}

private fun statusLabelResource(connection: String?): StringResource = when (connection) {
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
internal fun deliveryModes(provider: String?): List<String> = when (provider) {
    "omp" -> listOf("aside", "followUp", "steer")
    "zeroclaw", "commandcode" -> listOf("followUp", "steer")
    else -> emptyList()
}
internal fun thinkingLevels(provider: String?): List<String> = if (provider == "commandcode") COMMANDCODE_THINKING_LEVELS else THINKING_LEVELS
internal fun stopLabel(provider: String?): StringResource = if (provider == "commandcode") Res.string.stop_after_step else Res.string.stop_agent
internal fun newSessionTarget(sessions: List<SessionItem>, previous: SessionKey, agentId: String): SessionItem? =
    sessions.firstOrNull { it.agentId == agentId && it.key.origin == previous.origin &&
        it.key.provider == previous.provider && it.key.account == previous.account && it.key != previous }
internal fun sessionControlsAvailable(item: SessionItem?, state: ReadingState): Boolean =
    item != null && supportsSessionControl(item.key.provider) && item.agentId != null && !item.sub &&
        item.canMessage && state.messagesAllowed && state.messageGuard && state.connection == "connected"

private fun menuCurrentModel(model: String?, models: List<String>): String? = model?.let {
    if ('/' in it) it else models.firstOrNull { option -> option.substringAfter('/') == it }
}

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
    val controllers = linkedMapOf<String, ReadingController>()
    val states = linkedMapOf<String, ReadingState>()
    val owner = LocalLifecycleOwner.current
    apis.forEach { (origin, api) -> key(origin) {
        val controller = remember(api) { ReadingController(api, store, scope) { onUnauthorized(origin) } }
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
    val recentPage by recentLoad.collectAsStateWithLifecycle()
    val recentWindows = states.filterKeys { it !in needsLogin }.values.mapNotNull { it.recentWindow }
    val recentFooter = recentFooter(recentWindows, recentPage)
    fun loadMoreRecent() {
        if (!recentFooter.canLoadMore) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val previous = recentLoad.value
            val next = previous.begin()
            if (next == previous) return@launch
            recentLoad.value = next
            var anyLoaded = false
            try {
                anyLoaded = controllers.filterKeys { it !in needsLogin }.values
                    .map { async { it.refreshRecent(manual = true) } }.awaitAll().any { it }
            } finally {
                recentLoad.value = next.finish(anyLoaded)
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
    var pickerKey by remember { mutableStateOf<SessionKey?>(null) }
    val picker = rememberAttachmentPicker { uris ->
        if (pickerKey == controller.messages.state.value.key) controller.messages.select(uris)
        pickerKey = null
    }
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
    if (confirmNew && selected?.agentId != null) AlertDialog(
        onDismissRequest = { confirmNew = false },
        title = { Text(stringResource(Res.string.session_new)) },
        text = { Text(stringResource(Res.string.session_new_confirm)) },
        confirmButton = { TextButton(onClick = {
            confirmNew = false
            if (sessionControlsAvailable(selected, state) && supportsNewSession(selected.key.provider) && !composer.loading && !composer.sending && !composer.controlPending) {
                newTarget = selected.key to selected.agentId
                controller.messages.newSession(selected.agentId, confirmed = true)
            }
        }) { Text(stringResource(Res.string.confirm)) } },
        dismissButton = { TextButton(onClick = { confirmNew = false }) { Text(stringResource(Res.string.cancel)) } }
    )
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
    val asideAgent = selected?.agentId?.takeIf { selected.key.provider == "omp" && !selected.sub }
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
        // Menu em páginas: a principal lista os grupos; tocar num grupo troca o conteúdo pela lista dele, com "‹ Voltar".
        // Mantém a estrutura do menu estável, mas atualiza os valores quando as preferências chegam.
        val liveSession = selected
        val selected = remember(liveSession?.key) { liveSession }
        DisposableEffect(selected?.key) { onDispose { catalogMenu = false } }
        var page by remember(selected?.key) { mutableStateOf("") }
        LaunchedEffect(page) { scroll.scrollTo(0) }
        var modelQuery by remember(selected?.key) { mutableStateOf("") }
        val agentId = selected?.agentId
        val omp = selected?.key?.provider == "omp" && agentId != null && !selected.sub
        val sessionControls = supportsSessionControl(selected?.key?.provider) && agentId != null && selected?.sub == false
        val controls = if (agentId != null && selected?.sub == false) controlKinds(selected.key.provider) else emptySet()
        val canControl = callKey != selected?.key && liveSession?.agentId == agentId && sessionControlsAvailable(liveSession, state)
        val canChangeModel = canControl && !composer.controlPending
        @Composable fun Back() = DropdownMenuItem(text = { Text(stringResource(Res.string.back), style = MaterialTheme.typography.labelLarge) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(20.dp)) }, onClick = { modelQuery = ""; page = ""; catalogMenu = false })
        @Composable fun Group(label: StringResource, value: String?, target: String, enabled: Boolean = true, modifier: Modifier = Modifier) = DropdownMenuItem(
            text = { Column { Text(stringResource(label)); value?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) } } },
            modifier = modifier, trailingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) }, enabled = enabled, onClick = { page = target; if (target == "model") { catalogMenu = true; if (catalogError) catalogRetry++ } })
        @Composable fun Choice(label: String, checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
            DropdownMenuItem(text = { Text(label) }, modifier = modifier, leadingIcon = { RadioButton(selected = checked, onClick = null, enabled = enabled) }, enabled = enabled, onClick = onClick)
        val viewLabels = listOf("all" to Res.string.view_all, "prompts" to Res.string.view_prompts, "no_tools" to Res.string.view_no_tools)
        val deliverLabels = listOf("aside" to Res.string.deliver_aside, "followUp" to Res.string.deliver_follow_up, "steer" to Res.string.deliver_steer)
            .filter { it.first in deliveryModes(selected?.key?.provider) }
        // O modelo da sessão pode vir sem o provedor: o da lista que bate com ele, com o provedor.
        val commandCode = selected?.key?.provider == "commandcode"
        val currentModel = selected?.let { menuCurrentModel(it.model, availableModels) }
        when (page) {
            "view" -> { Back(); viewLabels.forEach { (value, label) -> Choice(stringResource(label), view == value) {
                selected?.key?.let { key -> viewFor = key to value; scope.launch { store.setSessionView(key, value) } }
                close()
            } } }
            "deliver" -> { Back(); deliverLabels.forEach { (mode, label) -> Choice(stringResource(label), messageDelivery(selected?.key?.provider, deliverMode) == mode) {
                selected?.key?.let { key -> deliverFor = key to mode; scope.launch { store.setSessionDeliverAs(key, mode) } }
                close()
            } } }
            "model" -> {
                Back()
                if (catalogError) DropdownMenuItem(text = { Text(stringResource(Res.string.network_error)) }, onClick = { catalogRetry++ })
                OutlinedTextField(
                    modelQuery, { modelQuery = it },
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    label = { Text(stringResource(Res.string.filter_models)) },
                    singleLine = true,
                )
                // Como no seletor dos papéis: por provedor/fabricante, a versão mais nova primeiro, sem variantes ocultas nem cópias datadas.
                var expandedProvider by remember { mutableStateOf<String?>(null) }
                val groups = remember(availableModels, currentModel, modelQuery) { modelPickerGroups(availableModels, currentModel, modelQuery) }
                fun chooseModel(model: String) {
                    controller.messages.setModel(agentId!!, model)
                    modelQuery = ""
                    close()
                }
                val prices = availablePrices
                val free = stringResource(Res.string.price_free)
                val intelligence = availableIntelligence
                val nonZdrModels = catalog?.nonZdrModels ?: selected?.nonZdrModels.orEmpty()
                val nonZdrLabel = stringResource(Res.string.model_non_zdr)
                val byPrice = modelOrderByPrice && prices.isNotEmpty()
                @Composable fun ModelChoice(model: String, modifier: Modifier = Modifier) {
                    val name = modelPickerLabel(model, byPrice, commandCode, nonZdrModels, nonZdrLabel)
                    Choice(name + modelPriceSuffix(prices[model], free, intelligence[model]), model == currentModel, modifier, enabled = canChangeModel) { chooseModel(model) }
                }
                if (prices.isNotEmpty()) {
                    Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(modifier = Modifier.testTag("model-order:provider"), selected = !modelOrderByPrice, onClick = { scope.launch { store.setModelOrderByPrice(false) } }, label = { Text(stringResource(if (commandCode) Res.string.model_menu else Res.string.models_order_provider)) })
                        FilterChip(modifier = Modifier.testTag("model-order:price"), selected = modelOrderByPrice, onClick = { scope.launch { store.setModelOrderByPrice(true) } }, label = { Text(stringResource(Res.string.models_order_price)) })
                    }
                }
                if (prices.isNotEmpty() || intelligence.isNotEmpty()) {
                    val hint = listOfNotNull(
                        if (prices.isNotEmpty()) stringResource(Res.string.price_per_million_hint) else null,
                        if (intelligence.isNotEmpty()) stringResource(Res.string.intelligence_index_hint) else null,
                    ).joinToString("\n")
                    Text(hint, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                }
                if (groups.isEmpty() && !catalogError) Text(
                    stringResource(if (selected?.modelCatalog != null && catalog == null) Res.string.files_loading else Res.string.models_no_results),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                )
                // Preço: lista única sem cabeçalhos, o mesmo recorte (busca e variantes ocultas) da ordem por provedor.
                if (byPrice) modelsByPrice(groups.flatMap { it.latest + it.older }, prices, currentModel).forEach { model ->
                    ModelChoice(model)
                } else groups.forEach { (provider, latest, older) ->
                    if (!commandCode) Text(providerLabel(provider), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    latest.forEach { model -> ModelChoice(model) }
                    if (older.isNotEmpty()) {
                        val expanded = expandedProvider == provider
                        DropdownMenuItem(
                            text = { Text(if (expanded) stringResource(Res.string.models_less) else "${stringResource(Res.string.models_more)} (${older.size})") },
                            trailingIcon = { Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null) },
                            onClick = { expandedProvider = if (expanded) null else provider },
                        )
                        if (expanded) older.forEach { model ->
                            ModelChoice(model, Modifier.padding(start = 16.dp))
                        }
                    }
                }
            }
            "thinking" -> { Back(); thinkingLevels(selected?.key?.provider).forEach { level -> Choice(thinkingLabel(level), level == selected!!.thinking, enabled = canChangeModel) { controller.messages.setThinking(agentId!!, level); close() } } }
            else -> {
                if (selected != null) DropdownMenuItem(
                    text = { Text(stringResource(Res.string.find_in_conversation)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    onClick = { close(); findOpen = true },
                )
                // «Arquivos» da conversa (principal ou subagente): só as entregas dessa sessão, direto.
                DropdownMenuItem(modifier = Modifier.testTag("files-menu"), enabled = selected != null, text = { Text(stringResource(Res.string.files_title)) }, onClick = { deliveriesOpen = true; close() })
                Group(Res.string.view_menu, viewLabels.firstOrNull { it.first == view }?.let { stringResource(it.second) }, "view", loaded)
                if (sessionControls) {
                    Group(Res.string.deliver_mode, deliverLabels.firstOrNull { it.first == messageDelivery(selected?.key?.provider, deliverMode) }?.let { stringResource(it.second) }, "deliver", loaded)
                    if (supportsNewSession(selected?.key?.provider)) DropdownMenuItem(modifier = Modifier.testTag("session-new"), text = { Text(stringResource(Res.string.session_new)) },
                        enabled = canControl && !composer.loading && !composer.sending && !composer.controlPending,
                        onClick = { confirmNew = true; close() })
                }
                if ("model" in controls) {
                    val hasModels = liveSession?.modelCatalog != null || availableModels.isNotEmpty()
                    Group(Res.string.model_menu, (currentModel ?: selected!!.model)?.let { if (commandCode) modelOptionLabel(it) else modelLabel(it) }, "model", canChangeModel && hasModels)
                    Group(Res.string.thinking_menu, selected?.thinking?.let { thinkingLabel(it) }, "thinking", canChangeModel)
                }
                if ("compact" in controls) DropdownMenuItem(modifier = Modifier.testTag("session-compact"), text = { Text(stringResource(Res.string.compact)) }, enabled = canChangeModel, onClick = { controller.messages.compact(agentId!!); close() })
                if (omp) {
                    DropdownMenuItem(modifier = Modifier.testTag("session-document-close"), text = { Text(stringResource(Res.string.session_document_close)) },
                        enabled = canControl && composer.key == selected?.key && !composer.loading && !composer.sending,
                        onClick = { controller.messages.documentAndClose(agentId!!); close() })
                    DropdownMenuItem(text = { Text(stringResource(Res.string.shake)) }, enabled = canChangeModel, onClick = { controller.messages.shake(agentId!!); close() })
                    DropdownMenuItem(modifier = Modifier.testTag("aside-menu"), text = { Text(stringResource(Res.string.aside_menu)) }, enabled = canControl, onClick = { if (desktop && wide) asidePinned = true else { controller.asides.open(agentId!!); asideOpen = true }; close() })
                }
                dismissItem()
            }
        }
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
    var showInfo by remember(selected?.key) { mutableStateOf(false) }
    if (showInfo && selected != null) SessionInfoSheet(api, selected, state.entries, state.truncated, onParent = { parent ->
        showInfo = false
        controller.openKey(parent)
    }) { showInfo = false }
    if (asideOpen && selected?.agentId != null) {
        CompositionLocalProvider(LocalUriHandler provides conversationUriHandler, LocalMarkdownFileDownload provides fileDownloader) {
            AsideSheet(controller.asides, api) { asideOpen = false; controller.asides.close() }
        }
    }
    if (filesOpen) FilesSheet(apis.getValue(listOrigin), downloadCenter(listOrigin), { onUnauthorized(listOrigin) }) { filesOpen = false }
    linkDownload?.let { path -> key(path) { LinkDownloadSheet(api, downloads, path, { onUnauthorized(api.origin) }) { linkDownload = null } } }
    if (deliveriesOpen && selected != null) DeliveriesSheet(api, selected, downloads, { onUnauthorized(api.origin) }) { deliveriesOpen = false }
    val listTopBar: @Composable (ReadingState) -> Unit = { state ->
        TopAppBar(
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(Res.string.app_name), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val statusLabel = stringResource(statusLabelResource(state.connection))
                    val canReconnect = state.connection == "offline" || state.connection == "reconnecting"
                    Box(
                        Modifier
                            .size(10.dp)
                            .background(statusDotColor(state.connection), CircleShape)
                            .let { if (canReconnect) it.clickable(onClick = ::reloadSessions) else it }
                            .semantics { contentDescription = statusLabel },
                    )
                }
            },
            actions = {
                IconButton(onClick = {
                    searchOpen = !searchOpen
                    if (!searchOpen) query = ""
                }, modifier = Modifier.testTag("session-search-toggle")) {
                    Icon(Icons.Default.Search, contentDescription = stringResource(Res.string.search_sessions))
                }
                Box {
                    val menuLabel = stringResource(Res.string.menu)
                    IconButton(onClick = { menuExpanded = true }, modifier = Modifier.testTag("list-menu").semantics { contentDescription = menuLabel }) { Icon(Icons.Default.MoreVert, contentDescription = null) }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }, modifier = Modifier.heightIn(max = MENU_MAX_HEIGHT)) {
                        liveCall?.takeIf { it.item.key.origin in controllers && it.item.key.origin !in needsLogin }?.let { call ->
                            DropdownMenuItem(text = { Text(stringResource(Res.string.live_return)) }, onClick = {
                                menuExpanded = false
                                val item = states.getValue(call.item.key.origin).sessions.firstOrNull { it.key == call.item.key }
                                open(item ?: call.item)
                            })
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.deliveries_refresh)) },
                            enabled = !reloadingSessions && !recentPage.loading,
                            onClick = { menuExpanded = false; reloadSessions() },
                        )
                        DropdownMenuItem(modifier = Modifier.testTag("files-menu"), text = { Text(stringResource(Res.string.files_title)) }, onClick = { menuExpanded = false; filesOpen = true })
                        DropdownMenuItem(text = { Text(stringResource(Res.string.notes_title)) }, onClick = { menuExpanded = false; notesOpen = true })
                        DropdownMenuItem(text = { Text(stringResource(Res.string.settings)) }, onClick = { menuExpanded = false; settingsOpen = true })
                        DropdownMenuItem(modifier = Modifier.testTag("add-server"), text = { Text(stringResource(Res.string.add_server)) }, onClick = { menuExpanded = false; onLogin(null) })
                    }
                }
            }
        )
    }
    val conversationTopBar: @Composable (SessionItem, Boolean) -> Unit = { selected, showBack ->
        Column {
            TopAppBar(
                title = {
                    val infoLabel = stringResource(Res.string.session_info)
                    Row(Modifier.clickable(onClickLabel = infoLabel) { showInfo = true }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CharacterAvatar(api, selected, 36.dp)
                        Column(Modifier.weight(1f)) {
                            Row {
                                Text(selected.title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            val subtitle = listOfNotNull(selected.characterName?.takeIf { it != selected.title }, selected.project?.substringAfterLast('/'),
                                selected.model?.takeIf { it.isNotBlank() }?.let(::shortModel), selected.thinking?.takeIf { it.isNotBlank() }?.let { thinkingLabel(it) }).joinToString(" · ")
                            Text(subtitle, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                },
                navigationIcon = {
                    if (showBack) {
                        val backLabel = stringResource(Res.string.back_sessions)
                        IconButton(onClick = controller::close, modifier = Modifier.semantics { contentDescription = backLabel }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
                    }
                },
                actions = { cast.actions() }
            )
            val agentId = selected.agentId
            val awaitingCatalog = catalogKey != null && catalog == null && !catalogError
            val choices = modelShortcutChoices(modelShortcuts,
                ompTools(selected.key.provider) && sessionControlsAvailable(selected, state),
                selected.model, selected.thinking, availableModels, composer.controlPending || awaitingCatalog)
            if (agentId != null) {
                // Teclas de atalho do desktop: as mesmas regras dos itens do menu ⋮ (nova sessão e dispensar confirmam).
                val main = !selected.sub
                val canControl = main && callKey != selected.key && sessionControlsAvailable(selected, state) && !composer.loading && !composer.sending
                PlatformShortcut(KeyShortcut.DocumentClose, canControl && selected.key.provider == "omp" && composer.key == selected.key) {
                    controller.messages.documentAndClose(agentId)
                }
                PlatformShortcut(KeyShortcut.NewSession, canControl && !composer.controlPending && supportsSessionControl(selected.key.provider) &&
                    supportsNewSession(selected.key.provider)) { confirmNew = true }
                val dismiss = cast.dismissSelected
                PlatformShortcut(KeyShortcut.Dismiss, dismiss != null) { dismiss?.invoke() }
                if (choices.isNotEmpty()) Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    choices.forEach { choice ->
                        val model = shortModel(choice.model)
                        val label = if (choice.thinking == null) model else "$model · ${thinkingLabel(choice.thinking)}"
                        val description = stringResource(Res.string.model_shortcut_use, label)
                        FilterChip(
                            selected = choice.selected,
                            enabled = choice.enabled,
                            onClick = {
                                if (catalogError) catalogRetry++
                                else if (!choice.selected) controller.messages.setModel(agentId, choice.model, choice.thinking)
                            },
                            modifier = Modifier.semantics { contentDescription = description },
                            label = { Text(label, Modifier.widthIn(max = 200.dp).clearAndSetSemantics {}, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        }
    }
    val accounts = states.values.map { it.accounts }
    val weeklyQuotas = remember(accounts) { weeklyQuotas(accounts.flatten()) }
    val listContent: @Composable ColumnScope.(ReadingState, Boolean) -> Unit = { state, highlight ->
            needsLogin.forEach { origin ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(serverLabel(origin), Modifier.weight(1f))
                    TextButton(modifier = Modifier.testTag("relogin:$origin"), onClick = { onLogin(origin) }) { Text(stringResource(Res.string.relogin)) }
                }
            }
            states.forEach { (origin, serverState) -> (serverState.error ?: "network".takeIf {
                serverState.recentRefreshFailed && !recentPage.loading && !recentPage.failed
            })?.let {
                Text((if (apis.size > 1) serverLabel(origin) + ": " else "") + stringResource(readingErrorResource(it)), color = MaterialTheme.colorScheme.error)
            } }
            if (apis.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(modifier = Modifier.testTag("server-filter:all"), selected = filter == null, onClick = { savedFilter = null }, label = { Text(stringResource(Res.string.filter_all)) })
                apis.keys.forEach { origin ->
                    FilterChip(modifier = Modifier.testTag("server-filter:${serverLabel(origin)}"), selected = filter == origin, onClick = { savedFilter = origin }, label = { Text(serverLabel(origin)) }, leadingIcon = {
                        val connection = if (origin in needsLogin) "offline" else states[origin]?.connection
                        val color = statusDotColor(connection)
                        val label = stringResource(statusLabelResource(connection))
                        Box(Modifier.size(10.dp).background(color, CircleShape).semantics { contentDescription = label })
                    })
                }
            }
            // Trocar de aba volta ao topo, com a busca escondida.
            fun showTab(index: Int) {
                sessionTab = index
                if (query.isEmpty()) {
                    searchOpen = false
                    scope.launch { withFrameNanos { }; sessionsList.scrollToItem(0) }
                }
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val tabs = listOf(Res.string.open_sessions, Res.string.recent_sessions, Res.string.favorite_sessions)
                tabs.forEachIndexed { index, label ->
                    SegmentedButton(
                        selected = sessionTab == index,
                        onClick = { showTab(index) },
                        shape = SegmentedButtonDefaults.itemShape(index, tabs.size),
                    ) { Text(stringResource(label)) }
                }
            }
            if (!state.terminalAllowed) Text(stringResource(Res.string.terminal_blocked))
            // Como num chat: a conversa com a resposta mais nova no topo.
            val items = markedSessions(state.sessions, state.marks, recent, query, favoritesOnly, visibleHits.keys)
            val resumeRuntimes = buildMap {
                if (recent) for ((origin, server) in apis) {
                    if ((filter == null || filter == origin) && actionsAvailable(states.getValue(origin), origin in needsLogin, false) &&
                        items.any { it.key.origin == origin && canResumeCast(it, it.key.provider) }) {
                        val runtime = key(server) {
                            produceState<String?>(null) {
                                try { value = catalogRuntime(server.request("/api/cast/models")) }
                                catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    if (e is ApiException && e.status == 401) onUnauthorized(origin)
                                }
                            }
                        }
                        put(origin, runtime.value)
                    }
                }
            }
            // Outra conversa subiu para o topo com a lista no topo: sem isto, a lista segura a que estava em cima (pela
            // chave) e a nova fica escondida acima dela.
            val top = items.firstOrNull()?.key?.serialize()
            var widened = false
            if (recent) states.forEach { (origin, serverState) ->
                if (filter != null && origin != filter) return@forEach
                val step = serverState.recentWindow?.requestedStep ?: return@forEach
                val previous = sessionsTopSteps.put(origin, step) ?: 1
                if (step > previous) widened = true
            }
            if (top != sessionsTop[0]) {
                if (!widened && !(recent && recentPage.loading) && sessionsTop[0] != null && sessionsList.firstVisibleItemIndex == 0) {
                    sessionsList.requestScrollToItem(0, sessionsList.firstVisibleItemScrollOffset)
                }
                sessionsTop[0] = top
            }
            if (searchOpen) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
                TextField(
                    query, { query = it },
                    Modifier.fillMaxWidth().focusRequester(focus).testTag("session-search"),
                    placeholder = { Text(stringResource(Res.string.search_sessions)) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        val closeLabel = stringResource(Res.string.search_close)
                        IconButton(onClick = { query = ""; searchOpen = false }, modifier = Modifier.semantics { contentDescription = closeLabel }) {
                            Icon(Icons.Default.Close, contentDescription = null)
                        }
                    },
                    singleLine = true,
                    shape = CircleShape,
                    colors = pillFieldColors(),
                )
            }
            PullToRefreshBox(isRefreshing = reloadingSessions, onRefresh = ::reloadSessions, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = sessionsList,
                modifier = Modifier.fillMaxSize(),
                // Os FABs ficam lado a lado: 56 dp de altura e 16 dp da margem do Scaffold.
                contentPadding = PaddingValues(bottom = 72.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (items.isEmpty()) item(key = "empty") {
                    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (query.isNotBlank()) {
                            Text(stringResource(Res.string.search_no_match), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                            TextButton(onClick = { query = "" }) { Text(stringResource(Res.string.search_clear)) }
                        } else {
                            Text(stringResource(Res.string.sessions_empty), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                items(items, key = { it.key.serialize() }) { session ->
                    Column(Modifier.fillMaxWidth().animateContentSize()) {
                    val marks = state.marks[session.key] ?: SessionMarks()
                    var marksMenu by remember(session.key) { mutableStateOf(false) }
                    val haptics = LocalHapticFeedback.current
                    // O clique direito abre o mesmo menu do toque longo, sem selecionar a sessão.
                    Box(Modifier.pointerInput(session.key) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                    event.changes.forEach { it.consume() }
                                    marksMenu = true
                                }
                            }
                        }
                    }) {
                    Row(Modifier.fillMaxWidth().testTag("session-row:${session.key.provider}:${session.key.sessionId}").then(if (highlight && selected?.key == session.key) Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp)) else Modifier).combinedClickable(onLongClickLabel = stringResource(Res.string.menu), onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); marksMenu = true }) { open(session) }.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            CharacterAvatar(apis.getValue(session.key.origin), session, 48.dp)
                            if (liveCall != null && callKey == session.key) {
                                LiveAvatarBadge(liveCall.phase, Modifier.align(Alignment.BottomEnd))
                            } else if (recent && canResumeCast(session, resumeRuntimes[session.key.origin])) {
                                IconButton(onClick = { open(session); resumeRequest = session.key }, modifier = Modifier.fillMaxSize()) {
                                    Icon(Icons.Default.PlayArrow, stringResource(Res.string.cast_resume) + ": " + session.title,
                                        Modifier.size(30.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape).padding(3.dp),
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            // Não lida: título, personagem e linha de status em negrito, como num chat.
                            val unread = state.unread[session.key]
                            val weight = if (unread != null) FontWeight.Bold else null
                            Text(session.title, style = MaterialTheme.typography.titleMedium, fontWeight = weight, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (marks.pinned) Icon(Icons.Default.PushPin, contentDescription = stringResource(Res.string.pinned_sessions), modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                if (marks.favorite) Icon(Icons.Default.Star, contentDescription = stringResource(Res.string.favorite_sessions), modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                Text(listOfNotNull(session.characterName?.takeIf { it != session.title }, session.project?.substringAfterLast('/'), session.model?.takeIf { it.isNotBlank() }?.let(::shortModel), session.thinking?.takeIf { it.isNotBlank() }?.let { thinkingLabel(it) }, serverLabel(session.key.origin).takeIf { apis.size > 1 && filter == null }).joinToString(" · "), modifier = Modifier.weight(1f).then(if (apis.size > 1 && filter == null) Modifier.testTag("session-server:${serverLabel(session.key.origin)}") else Modifier), style = MaterialTheme.typography.bodyMedium, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                // Última interação no fim da linha do avatar: a primeira linha fica toda para o título.
                                // Trabalhando: o tempo fica só na linha de estado abaixo, sem um segundo relógio.
                                val closed = recent && session.agentId == null
                                val lastReply = session.replies.lastOrNull()
                                val lastInteraction = if (closed) maxOf(session.lastAt ?: 0L, lastReply ?: 0L).takeIf { it > 0 }
                                    else lastReply ?: session.lastAt
                                lastInteraction?.takeUnless { session.agentId != null && session.status == "working" }?.let {
                                    Text(
                                        if (closed) remember(it) { platformRecentTime(it, uiNowMillis()) } else relativeTime(it, short = true),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (unread != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                unread?.let { count ->
                                    val label = pluralStringResource(Res.plurals.unread_replies, count, count)
                                    Badge(Modifier.semantics { contentDescription = label }, containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                                        Text(if (count >= REPLIES_SHOWN) "$REPLIES_SHOWN+" else count.toString(), style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                            if (session.agentId != null && session.status == "working") {
                                StatusLine(session, compact = LocalCompactSessionStatus.current || LocalDesktopWindow.current != null)
                            }
                            visibleHits[session.key]?.let { hit ->
                                Text(
                                    stringResource(if (hit.role == "user") Res.string.search_hit_prompt else Res.string.search_hit_reply, hit.snippet),
                                    Modifier.testTag("session-search-hit:${session.key.sessionId}"),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (session.permission) TextButton(onClick = { permissionSession = session }) { Text(stringResource(Res.string.permission_pending), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                        DropdownMenu(expanded = marksMenu, onDismissRequest = { marksMenu = false }, offset = DpOffset(60.dp, 0.dp), modifier = Modifier.heightIn(max = MENU_MAX_HEIGHT)) {
                            DropdownMenuItem(
                                text = { Text(stringResource(if (marks.pinned) Res.string.unpin_session else Res.string.pin_session)) },
                                leadingIcon = { Icon(if (marks.pinned) Icons.Default.PushPin else Icons.Outlined.PushPin, contentDescription = null) },
                                onClick = { marksMenu = false; controllers.getValue(session.key.origin).toggleMark(session.key, pin = true) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(if (marks.favorite) Res.string.unfavorite_session else Res.string.favorite_session)) },
                                leadingIcon = { Icon(if (marks.favorite) Icons.Default.Star else Icons.Outlined.StarBorder, contentDescription = null) },
                                onClick = { marksMenu = false; controllers.getValue(session.key.origin).toggleMark(session.key, pin = false) },
                            )
                            casts.getValue(session.key.origin).dismissFor(session) { marksMenu = false }
                        }
                    }
                    // Subagentes e advisors pendurados no principal enquanto trabalham; somem sozinhos quando terminam.
                    session.subagents.forEachIndexed { i, sub -> SubagentBranch(apis.getValue(session.key.origin), sub, last = i == session.subagents.lastIndex) { open(subSession(session, sub)) } }
                    }
                }
                if (recent && (recentFooter.days != null || recentPage.loading || recentPage.failed)) item(key = "recent-window") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        recentFooter.days?.let { days ->
                            Text(stringResource(Res.string.recent_window, days), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (recentPage.failed) Text(
                            stringResource(Res.string.recent_load_more_failed),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        if (recentPage.loading || recentFooter.canLoadMore) {
                            TextButton(onClick = ::loadMoreRecent, enabled = !recentPage.loading && !reloadingSessions, modifier = Modifier.testTag("recent-load-more")) {
                                Text(stringResource(if (recentPage.loading) Res.string.recent_loading_more else Res.string.recent_load_more))
                            }
                        }
                    }
                }
            }
            }
    }
    val conversationContent: @Composable ColumnScope.(SessionItem, ReadingState) -> Unit = { selected, state ->
            val results = state.entries.filter { it.kind == "result" }.groupBy { it.toolUseId }
            // Lista invertida: o índice 0 é a entrada mais nova. A conversa já abre no fim, sem rolar por todo o histórico.
            val listState = remember(selected.key) { LazyListState() }
            val following by remember(listState, findOpen) {
                derivedStateOf { !findOpen && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }
            }
            var readingAnchor by remember(selected.key) { mutableStateOf<Pair<Float, () -> Float>?>(null) }
            // Gesto da pessoa desde que a conversa abriu: um swipe rápido termina antes da restauração e ela não pode desfazê-lo.
            var userScrolled by remember(selected.key) { mutableStateOf(false) }
            val dragging by listState.interactionSource.collectIsDraggedAsState()
            LaunchedEffect(dragging) { if (dragging) { readingAnchor = null; userScrolled = true } }
            val manualScroll = remember(listState) {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (source == NestedScrollSource.UserInput && available.y != 0f) { readingAnchor = null; userScrolled = true }
                        return Offset.Zero
                    }
                }
            }
            LaunchedEffect(readingAnchor) {
                val (before, now) = readingAnchor ?: return@LaunchedEffect
                // Aguarda a posição medida, não um número de quadros: o markdown pode terminar depois deles.
                // A correção usa scrollBy: não pode cancelar a si própria ao iniciar essa rolagem. Dura pouco: segurar
                // o cabeçalho para sempre fazia a lista pular a cada mudança de altura tardia (resumo, diagrama).
                kotlinx.coroutines.withTimeoutOrNull(1_500) {
                    snapshotFlow { now() }.collect { position ->
                        val delta = before - position
                        if (kotlin.math.abs(delta) >= 1f) listState.scrollBy(delta)
                    }
                }
                readingAnchor = null
            }
            var unread by remember(selected.key) { mutableIntStateOf(0) }
            var previousLastId by remember(selected.key) { mutableStateOf<String?>(null) }
            val shown = remember(state.entries, view) { visibleEntries(state.entries, view) }
            val rows = remember(shown) { groupTurn(shown) }
            var restored by remember(selected.key) { mutableStateOf(false) }
            val rowIds = remember(rows) { rows.asReversed().map { it.entry.id } }
            val currentRowIds by rememberUpdatedState(rowIds)
            // Restaura uma vez por abertura: relançar a cada mudança das linhas recomeçava no meio da medição.
            LaunchedEffect(listState, state.readingLoaded, loaded, rowIds.isEmpty(), findOpen) {
                if (findOpen) {
                    readingAnchor = null
                    userScrolled = true
                }
                if (!state.readingLoaded || !loaded || restored || rowIds.isEmpty()) return@LaunchedEffect
                val position = controller.readingPosition()
                val index = readingIndex(currentRowIds, position)
                val offset = if (index == null || position.following) 0 else position.offset
                // A janela pode ter descartado a entrada antiga; nesse caso abre a mais antiga disponível. O índice é
                // resolvido pela chave a cada passo: entradas novas podem chegar durante a medição.
                fun target() = readingIndex(currentRowIds, position) ?: currentRowIds.lastIndex
                // O markdown (e o diagrama) mede depois da primeira composição. Com a entrada ainda baixa, o offset
                // salvo passaria do fim dela e a lista pularia para a seguinte, que nunca chega a ser medida. Por isso
                // compõe a entrada no pé primeiro, espera a altura dela parar de mudar e só então aplica o offset.
                if (!userScrolled) listState.scrollToItem(target(), 0)
                if (offset > 0 && !userScrolled) kotlinx.coroutines.withTimeoutOrNull(1_500) {
                    fun size() = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target() }?.size
                    var last = size()
                    while (!userScrolled) {
                        kotlinx.coroutines.delay(120)
                        val now = size()
                        if (now != null && now == last) break
                        last = now
                    }
                }
                if (!userScrolled) listState.scrollToItem(target(), offset)
                restored = true
            }
            val conversationVisible = !asideOpen && !filesOpen && linkDownload == null && !deliveriesOpen && !showInfo && permissionSession == null
            val readingAtEnd = conversationVisible && state.readingLoaded && (restored || userScrolled) && following
            DisposableEffect(controller, selected.key, owner, readingAtEnd) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) controller.setReadingVisible(selected.key, readingAtEnd)
                    if (event == Lifecycle.Event.ON_PAUSE) controller.setReadingVisible(selected.key, false)
                }
                owner.lifecycle.addObserver(observer)
                onDispose {
                    owner.lifecycle.removeObserver(observer)
                    controller.setReadingVisible(selected.key, false)
                }
            }
            val searching by rememberUpdatedState(findOpen)
            LaunchedEffect(listState, restored) {
                if (!restored) return@LaunchedEffect
                snapshotFlow {
                    val id = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }?.key as? String
                    id?.let { ReadingPosition(it, listState.firstVisibleItemScrollOffset, !searching && listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) }
                }.collect { position -> if (position != null) controller.position(selected.key, position) }
            }
            val recovered = remember(state.entries) { recoveredErrors(state.entries) }
            val findTerm = remember(findQuery) { normalizeFindQuery(findQuery) }
            val matches = if (findOpen && findTerm.isNotEmpty()) {
                val interrupted = stringResource(Res.string.response_interrupted)
                // O stream pode alterar uma só mensagem sem mudar as outras linhas.
                val memo = remember(selected.key) { mutableMapOf<String, Pair<String, List<FindBlock>>>() }
                val texts = remember(rows, recovered, interrupted) {
                    memo.keys.retainAll(rowIds.toSet())
                    rows.map { (entry) ->
                        val raw = when (entry.kind) {
                            "user", "assistant" -> entry.text
                            "system" -> if (entry.id in recovered) interrupted else entry.text
                            else -> null
                        } ?: return@map emptyList()
                        val cached = memo[entry.id]
                        if (cached?.first == raw) cached.second else {
                            val blocks = if (entry.kind == "system") listOf(FindBlock(0, raw)) else findMarkdownBlocks(chatMarkdown(raw))
                            memo[entry.id] = raw to blocks
                            blocks
                        }
                    }
                }
                remember(texts, findTerm) { conversationMatches(texts, findTerm) }
            } else emptyList()
            val findBlocksByEntry = remember(matches, rows) {
                matches.groupBy { rows[it.message].entry.id }.mapValues { (_, occurrences) ->
                    occurrences.mapTo(mutableSetOf()) { it.location.block }
                }
            }
            var activeFind by remember(selected.key, findOpen, findQuery) { mutableStateOf<Pair<String, FindLocation>?>(null) }
            var findStep by remember(selected.key, findOpen) { mutableIntStateOf(0) }
            val findIndex = if (matches.isEmpty()) -1 else {
                val active = matches.indexOfFirst { rows[it.message].entry.id == activeFind?.first && it.location == activeFind?.second }
                if (active >= 0) active else {
                    // O maior índice visível na lista invertida corresponde à mensagem mais alta na tela.
                    val top = listState.layoutInfo.visibleItemsInfo.lastOrNull { it.index < rows.size }?.index
                    initialFindIndex(matches, if (top == null) 0 else rows.lastIndex - top)
                }
            }
            val findMatch = matches.getOrNull(findIndex)
            val findEntry = findMatch?.let { rows[it.message].entry }
            val findId = findEntry?.id
            val findLocation = findMatch?.location
            val findAnchor = remember(listState, findQuery, findId, findLocation, findStep) {
                findLocation?.let { CompletableDeferred<FindAnchor>() }
            }
            var findViewport by remember(listState) { mutableStateOf<LayoutCoordinates?>(null) }
            val findPadding = with(LocalDensity.current) { 8.dp.roundToPx() }
            val findCanSummarize = remember(findEntry, summarizeReplies) {
                findEntry != null && canSummarizeReply(findEntry) &&
                    (summarizeReplies || replyBrief(findEntry.text).isNotEmpty())
            }
            LaunchedEffect(findAnchor, findCanSummarize, state.readingLoaded) {
                val entry = findEntry ?: return@LaunchedEffect
                val location = findLocation ?: return@LaunchedEffect
                val target = findAnchor ?: return@LaunchedEffect
                activeFind = entry.id to location
                readingAnchor = null
                if (findCanSummarize && entry.id !in state.reading.expanded) controller.expand(selected.key, entry.id, true)
                if (listState.layoutInfo.visibleItemsInfo.none { it.key == entry.id }) {
                    val index = currentRowIds.indexOf(entry.id)
                    if (index < 0) return@LaunchedEffect
                    listState.animateScrollToItem(index)
                }
                val anchor = target.await()
                val viewport = snapshotFlow { findViewport }.filterNotNull().first()
                val y = anchor.revealIn(viewport, findPadding) ?: return@LaunchedEffect
                // A rolagem positiva na lista invertida desloca a linha para baixo.
                listState.animateScrollBy(findPadding - y)
            }
            if (findOpen) {
                fun step(direction: Int) {
                    val target = matches.getOrNull(stepFindIndex(findIndex, matches.size, direction)) ?: return
                    activeFind = rows[target.message].entry.id to target.location
                    findStep++
                }
                ConversationFindBar(findQuery, { findQuery = it }, findTerm.isNotEmpty(), findIndex, matches.size, { step(-1) }, { step(1) }, ::closeFind)
            }
            state.error?.let { error -> Text(stringResource(readingErrorResource(error)), color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(1.dp))
            if (selected.agentId == null) Text(stringResource(Res.string.history_read_only))
            if (!state.terminalAllowed) Text(stringResource(Res.string.terminal_blocked))
            state.readingError?.let { error ->
                Text(stringResource(when (error) { "forbidden" -> Res.string.terminal_blocked; "missing" -> Res.string.reading_missing; "oversize" -> Res.string.reading_oversize; else -> Res.string.reading_offline }), color = MaterialTheme.colorScheme.error)
            }
            if (state.reduced) Text(stringResource(Res.string.window_reduced))
            val lastId = shown.lastOrNull()?.id
            val working = selected.agentId != null && selected.status == "working"
            LaunchedEffect(following) { if (following) unread = 0 }
            // Ao enviar, volta a seguir o fim: o prompt e a resposta que chegam aparecem sem rolar à mão.
            fun stickToEnd() { if (!findOpen) { readingAnchor = null; unread = 0; scope.launch { listState.scrollToItem(0) } } }
            // Entrada nova no pé seguindo o fim: a lista seguraria o item que estava no pé, pela chave, e o novo ficaria
            // escondido abaixo. Pedido ainda na composição, antes da medida que o insere: sem um quadro com o botão "↓"
            // piscando.
            val bottom = rows.lastOrNull()?.entry?.id
            val bottomSeen = remember(selected.key) { arrayOfNulls<String>(1) }
            val wasFollowing = following
            if (bottom != bottomSeen[0]) {
                if (wasFollowing && restored && readingAnchor == null) listState.requestScrollToItem(0)
                bottomSeen[0] = bottom
            }
            LaunchedEffect(lastId) {
                val before = previousLastId
                previousLastId = lastId
                if (before == null || lastId == null || wasFollowing) return@LaunchedEffect
                val index = shown.indexOfLast { it.id == before }
                unread += if (index >= 0) shown.size - index - 1 else 1
            }
            // Painel de tarefas flutuante: abre e fecha pela linha de progresso e fica aberto ao trocar de conversa.
            var tasksPanel by rememberSaveable { mutableStateOf(false) }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                CompositionLocalProvider(LocalUriHandler provides conversationUriHandler, LocalMarkdownFileDownload provides fileDownloader) {
                val viewportModifier = if (findOpen) Modifier.onGloballyPositioned { findViewport = it } else Modifier
                val pendingQuestion = selected.permission && selected.permissionQuestion
                val answerButton: @Composable () -> Unit = {
                    TextButton(onClick = { permissionSession = selected }, modifier = Modifier.testTag("answer-pending-question")) {
                        Text(stringResource(Res.string.permission_answer))
                    }
                }
                LazyColumn(Modifier.fillMaxSize().then(viewportModifier).nestedScroll(manualScroll).testTag("conversation-list"), state = listState, reverseLayout = true, contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
                    // Mantém os índices de busca e restauração mesmo quando a pergunta aparece.
                    if (pendingQuestion && rows.isEmpty()) item { answerButton() }
                    items(rows.asReversed(), key = { it.entry.id }) { row ->
                        val entry = row.entry
                        val find = findBlocksByEntry[entry.id]?.let { blocks ->
                            val current = entry.id == findId
                            FindRowRender(findTerm, blocks, findLocation.takeIf { current }, findAnchor.takeIf { current })
                        }
                        Column {
                            EntryView(entry, results, row.count, row.tools, recovered = entry.id in recovered, cachedSummary = controller.summary(entry), expanded = entry.id in state.reading.expanded, onExpanded = { controller.expand(selected.key, entry.id, it) }, summarize = if (summarizeReplies) { text -> controller.summarize(entry, text) } else null, api = api, find = find) { before, now ->
                                // A lista é invertida: o item cresce para cima. Acompanha a posição medida do cabeçalho
                                // até a pessoa rolar ou tocar noutro cabeçalho, inclusive nas medidas tardias do markdown.
                                readingAnchor = before to now
                                // Entrada do pé com offset grande: ao recolher, o offset passaria do fim dela e a lista
                                // pularia para outra, sem medir o cabeçalho. Zera o offset; a âncora acima o devolve ao lugar.
                                val index = rowIds.indexOf(entry.id)
                                if (index >= 0 && index == listState.firstVisibleItemIndex) listState.requestScrollToItem(index)
                            }
                            if (pendingQuestion && row === rows.last()) answerButton()
                        }
                    }
                    if (state.truncated) item {
                        Text(stringResource(Res.string.window_truncated), Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                }
                if (!findOpen && !following && rows.isNotEmpty()) {
                    val label = stringResource(Res.string.go_to_end)
                    SmallFloatingActionButton(onClick = { stickToEnd() }, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).semantics { contentDescription = label }, shape = CircleShape) {
                        BadgedBox(badge = { if (unread > 0) Badge { Text(unread.toString()) } }) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = null) }
                    }
                }
                if (tasksPanel && selected.tasks.isNotEmpty()) TasksPanel(selected.tasks, Modifier.align(Alignment.TopEnd).padding(top = 8.dp)) { tasksPanel = false }
            }
            // Avatar parado na linha de estado: animar o "digitando" no pé redesenhava a tela a 60 qps enquanto o agente trabalhava.
            if (working) Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CharacterAvatar(api, selected, 20.dp)
                StatusLine(selected, Modifier.weight(1f))
            }
            val progress = remember(selected.tasks) { taskProgress(selected.tasks) }
            if (progress != null && progress.done < progress.total) TaskProgressLine(progress) { tasksPanel = !tasksPanel }
            var everLive by remember(selected.key) { mutableStateOf(selected.agentId != null) }
            if (selected.agentId != null && !everLive) everLive = true
            val showComposer = composer.key == selected.key && !selected.sub && (
                selected.agentId != null || (everLive && (state.connection != "connected" || !state.snapshotReady))
            )
            if (showComposer) {
                val agentId = selected.agentId
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) composerArea@{
                val enabled = agentId != null && selected.canMessage && state.messagesAllowed && state.messageGuard && state.connection == "connected"
                val omp = ompTools(selected.key.provider)
                val tokens = selected.contextTokens
                val window = selected.contextWindow
                val fraction = if (reliableContext(selected.key.provider, tokens, window)) {
                    (tokens!!.toFloat() / window!!).coerceIn(0f, 1f)
                } else null
                val contextLabel = fraction?.let {
                    stringResource(Res.string.context_usage, (it * 100).toInt(), tokens!! / 1000, window!! / 1000)
                }
                var confirmShake by remember(selected.key) { mutableStateOf(false) }
                val canShake = enabled && omp
                if (confirmShake && canShake) AlertDialog(
                    onDismissRequest = { confirmShake = false },
                    title = { Text(stringResource(Res.string.shake)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(Res.string.shake_confirm))
                            contextLabel?.let { Text(it) }
                        }
                    },
                    confirmButton = { TextButton(onClick = {
                        confirmShake = false
                        if (controller.messages.state.value.key == selected.key) controller.messages.shake(agentId!!)
                    }) { Text(stringResource(Res.string.confirm)) } },
                    dismissButton = { TextButton(onClick = { confirmShake = false }) { Text(stringResource(Res.string.cancel)) } }
                )
                val liveEntry = key(controller, selected.key, agentId) {
                    LiveControls(controller, state, composer, selected,
                        agentId != null && conversationVisible && !findOpen && selected.key.origin !in needsLogin && pickerKey == null,
                        scope, ::stickToEnd)
                }
                if (liveEntry?.active == true) return@composerArea
                val startLive = liveEntry?.start
                composer.progress?.let { Text(stringResource(Res.string.attachment_progress, it), style = MaterialTheme.typography.bodySmall) }
                if (!state.accessReady) {
                    if (state.connection != "connected" && state.connection != "reconnecting") ChatBanner(stringResource(Res.string.reading_offline))
                } else if (!state.messagesAllowed) ChatBanner(stringResource(Res.string.messages_blocked))
                else if (!state.messageGuard) ChatBanner(stringResource(Res.string.message_guard_required))
                else if (agentId != null && !selected.canMessage) ChatBanner(stringResource(Res.string.message_unavailable))
                if (supportsSessionControl(selected.key.provider)) {
                    composer.control?.takeUnless { it.status == "delivered" }?.let { control -> Text(stringResource(when (control.status) {
                        "queued", "sent" -> Res.string.stop_pending
                        "failed" -> Res.string.stop_failed
                        else -> Res.string.stop_unknown
                    })) }
                    (composer.control?.error ?: composer.controlError)?.takeIf { it != "unknown" && it != "failed" && it != "confirm" }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (composer.controlError == "failed") Text(stringResource(Res.string.stop_failed), color = MaterialTheme.colorScheme.error)
                    if (composer.controlError == "confirm") AlertDialog(
                        onDismissRequest = { controller.messages.dismissControlConfirmation() },
                        title = { Text(stringResource(stopLabel(selected.key.provider))) },
                        text = { Text(stringResource(Res.string.stop_unknown)) },
                        confirmButton = { TextButton(onClick = {
                            if (!omp || controller.messages.state.value.key == selected.key) {
                                controller.messages.interrupt(agentId!!, confirmed = true)
                            }
                        }) { Text(stringResource(Res.string.confirm)) } },
                        dismissButton = { TextButton(onClick = { controller.messages.dismissControlConfirmation() }) { Text(stringResource(Res.string.cancel)) } }
                    )
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    composer.draft.attachments.forEach { attachment ->
                        val removeLabel = stringResource(Res.string.attachment_remove)
                        InputChip(selected = false, onClick = { controller.messages.remove(attachment) }, label = { Text(attachment.name, maxLines = 1) }, trailingIcon = { Icon(Icons.Default.Close, contentDescription = removeLabel, modifier = Modifier.size(18.dp)) })
                        if (attachment.uri in composer.unavailable) Text(stringResource(Res.string.attachment_reselect), color = MaterialTheme.colorScheme.error)
                        else if (!attachment.persistent) Text(stringResource(Res.string.attachment_temporary), style = MaterialTheme.typography.bodySmall)
                    }
                }
                composer.operation?.takeUnless { it.status == "delivered" || (it.status == "unknown" && !composer.showUnknownOperation) }?.let { operation -> ChatBanner(stringResource(when (operation.status) {
                    "queued" -> Res.string.message_queued
                    "sent" -> Res.string.message_sent
                    "failed" -> Res.string.message_failed
                    else -> Res.string.message_unknown
                }), Modifier.testTag("message-status-${operation.status}")) }
                composer.commandResult?.let { result ->
                    LaunchedEffect(result) { if (result.status == "sent") { kotlinx.coroutines.delay(4000); controller.messages.dismissCommandResult() } }
                    val what = stringResource(when (result.kind) { "model" -> Res.string.model_menu; "thinking" -> Res.string.thinking_menu; "compact" -> Res.string.compact; "slash" -> Res.string.slash_command; else -> Res.string.shake_short })
                    ChatBanner(stringResource(when (result.status) { "pending" -> Res.string.command_pending; "sent" -> Res.string.command_sent; "failed" -> Res.string.command_failed; else -> Res.string.command_unknown }, what))
                }
                val inputFocus = remember(selected.key) { FocusRequester() }
                var fieldValue by remember(selected.key) { mutableStateOf(TextFieldValue()) }
                val draftText = composer.draft.text
                val draft = remember(omp, draftText) {
                    if (omp) decodeSkillDraft(draftText) else SkillDraft(emptyList(), draftText)
                }
                val inputValue = if (fieldValue.text == draft.body) fieldValue else TextFieldValue(draft.body, TextRange(draft.body.length))
                SideEffect { if (inputValue != fieldValue) fieldValue = inputValue }
                val skillAgent = state.skillAgent(selected)?.takeIf {
                    selected.key.origin !in needsLogin && !composer.loading && !composer.sending
                }
                var editingSkill by remember(selected.key, skillAgent) { mutableStateOf(false) }
                val command = if (editingSkill && inputValue.selection.collapsed)
                    skillCommand(inputValue.text, inputValue.selection.end) else null
                val candidate = if (skillAgent != null) slashName(draft.body) else null
                val loaded = if (skillAgent != null && (command != null || candidate != null)) {
                    key(selected.key, skillAgent) {
                        rememberSkillCatalog(apis.getValue(selected.key.origin), selected, skillAgent, store) {
                            onUnauthorized(selected.key.origin)
                        }
                    }
                } else null
                val catalog = loaded?.first.orEmpty()
                val slash = catalog.hasCommand(candidate)
                val resolving = candidate != null && loaded == null
                val validCommand = (candidate != null || command?.start == 0) && draft.names.isEmpty() &&
                    composer.draft.attachments.isEmpty() && validSlash(draft.body)
                if (slash) ChatBanner(stringResource(if (validCommand) Res.string.slash_hint else Res.string.slash_invalid))
                val nested = if (editingSkill && command == null && candidate != null &&
                    inputValue.selection.collapsed && inputValue.selection.end == candidate.length + 1 &&
                    catalog.any { it.command && it.name.startsWith(candidate, ignoreCase = true) })
                    SkillCommand(0, candidate) else null
                val token = (command ?: nested)?.takeUnless { slash && it.start != 0 }
                fun sendDraft(confirmed: Boolean = false) {
                    val targetAgent = agentId ?: return
                    val live = controller.messages.state.value
                    if (live.key != selected.key || live.draft != composer.draft || resolving ||
                        controller.state.value.skillAgent(selected) != skillAgent) return
                    stickToEnd()
                    if (slash) controller.messages.slash(targetAgent, catalog, composer.draft)
                    else controller.messages.send(targetAgent, confirmed)
                }
                composer.error?.let { error -> if (error != "confirm" && error != "confirm-close") {
                    Text(stringResource(when (error) { "storage" -> Res.string.storage_error; "attachment" -> Res.string.attachment_error; "attachments_expired" -> Res.string.attachments_expired; else -> Res.string.message_send_error }), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { if (error == "send-close") { agentId?.let { stickToEnd(); controller.messages.documentAndClose(it) } } else sendDraft() },
                        enabled = enabled && !composer.loading && !composer.sending && (error == "send-close" || (composer.unavailable.isEmpty() && (composer.draft.text.isNotBlank() || composer.draft.attachments.isNotEmpty())))) {
                        Text(stringResource(Res.string.confirm))
                    }
                } }
                if (composer.error in setOf("confirm", "confirm-close") && agentId != null) AlertDialog(
                    onDismissRequest = { controller.messages.dismissConfirmation() },
                    title = { Text(stringResource(Res.string.message_retry_title)) },
                    text = { Text(stringResource(Res.string.message_retry_warning)) },
                    confirmButton = { TextButton(onClick = { if (composer.error == "confirm-close") { stickToEnd(); controller.messages.documentAndClose(agentId, confirmed = true) } else sendDraft(confirmed = true) }) { Text(stringResource(Res.string.confirm)) } },
                    dismissButton = { TextButton(onClick = { controller.messages.dismissConfirmation() }) { Text(stringResource(Res.string.cancel)) } }
                )
                var skillStorageError by remember(selected.key) { mutableStateOf(false) }
                fun editSkill(next: SkillDraft, cursor: Int, complete: Boolean = false) {
                    editingSkill = complete
                    fieldValue = TextFieldValue(next.body, TextRange(cursor))
                    controller.messages.edit(text = next.encode())
                    inputFocus.requestFocus()
                }
                if (skillStorageError) ChatBanner(stringResource(Res.string.storage_error))
                val completing = editingSkill && slash && validCommand && inputValue.selection == TextRange(draft.body.length) &&
                    draft.body.getOrNull(candidate!!.length + 1) == ' '
                val skillKey = if (skillAgent != null && completing) {
                    CompletionPicker(apis.getValue(selected.key.origin), selected.key, skillAgent, draft.body,
                        Modifier.weight(1f, fill = false), onDismiss = { editingSkill = false }) { text ->
                        val live = controller.messages.state.value
                        if (editingSkill && fieldValue == inputValue && live.key == selected.key &&
                            live.draft == composer.draft && !live.loading && !live.sending &&
                            controller.state.value.skillAgent(selected) == skillAgent)
                            editSkill(draft.copy(body = text), text.length, complete = true)
                    }
                } else if (skillAgent != null && token != null && loaded != null) {
                    key(selected.key, skillAgent) {
                        val account = SkillAccount(selected.key)
                        val epoch = remember(account) { store.conversationEpoch(account.origin) }
                        fun persistSkill(update: (SkillHistory) -> SkillHistory) {
                            scope.launch {
                                try { store.updateSkillHistory(account, epoch, update) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { skillStorageError = true }
                            }
                        }
                        val currentCommand = token
                        SkillPicker(
                            catalog, loaded.second, currentCommand, Modifier.weight(1f, fill = false),
                            canInsert = {
                                if (it.command) validCommand && draft.insertCommand(currentCommand, it.name) != null
                                else draft.fits(currentCommand, it.name)
                            },
                            onDismiss = { editingSkill = false },
                            onChoose = { entry ->
                                val name = entry.name
                                val live = controller.messages.state.value
                                if (live.key == selected.key && live.draft.text == draftText && !live.loading && !live.sending &&
                                    controller.state.value.skillAgent(selected) == skillAgent) {
                                    if (entry.command && live.draft.attachments.isEmpty()) {
                                        draft.insertCommand(currentCommand, name)?.let { editSkill(it, name.length + 2, complete = true) }
                                    } else if (!entry.command) draft.choose(currentCommand, name)?.let { next ->
                                        editSkill(next, currentCommand.start)
                                        persistSkill { it.selected(name) }
                                    }
                                }
                            },
                            onFavorite = { name, favorite -> persistSkill { it.favorite(name, favorite) } },
                        )
                    }
                } else null
                if (draft.names.isNotEmpty()) SkillChips(draft.names) { name ->
                    val live = controller.messages.state.value
                    if (live.key == selected.key && live.draft.text == draftText && !live.loading && !live.sending)
                        editSkill(draft.copy(names = draft.names - name), inputValue.selection.end)
                }
                val showPredictions = state.connection == "connected" && !composer.loading && !composer.sending &&
                    draftText.isEmpty() && composer.draft.attachments.isEmpty() && selected.predictions.isNotEmpty()
                fun acceptPrediction(text: String) {
                    fieldValue = TextFieldValue(text, TextRange(text.length))
                    controller.messages.edit(text = text)
                    inputFocus.requestFocus()
                }
                // Fica composto mesmo sem previsões visíveis: o diálogo aberto não some se elas piscarem.
                key(selected.key) { PredictionChoices(selected.predictions, ::acceptPrediction, visible = showPredictions) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    val attachLabel = stringResource(Res.string.attach_files)
                    val sendLabel = stringResource(Res.string.send_message)
                    val stopLabel = stringResource(stopLabel(selected.key.provider))
                    val showStop = supportsSessionControl(selected.key.provider) &&
                        (selected.status in setOf("working", "busy", "shell") || selected.permission)
                    val canStop = showStop && enabled && !composer.loading && !composer.sending &&
                        composer.control?.status !in setOf("queued", "sent")
                    val canAttach = agentId != null && state.connection == "connected" && !slash && !composer.loading && composer.draft.attachments.size < MAX_ATTACHMENTS
                    fun currentSession() = controller.messages.state.value.key == selected.key
                    fun attach() { if (!omp || currentSession()) { pickerKey = selected.key; picker() } }
                    fun stop() { val targetAgent = agentId ?: return; if (!omp || currentSession()) controller.messages.interrupt(targetAgent) }
                    val canSend = enabled && !resolving && (if (slash) validCommand && !composer.controlPending else skillKey == null) &&
                        !composer.loading && !composer.sending && composer.unavailable.isEmpty() &&
                        (composer.draft.text.isNotBlank() || composer.draft.attachments.isNotEmpty())
                    fun send() { if (canSend) sendDraft() }
                    // Shift chega como tecla própria; o Return com Shift só aparece como ação Enviar (iOS).
                    val shiftHeld = remember { booleanArrayOf(false) }
                    // iOS/Mac: o Return do teclado físico chega pelo comando de tecla do AppDelegate (Shift+Return e colar não passam por ele).
                    var inputFocused by remember { mutableStateOf(false) }
                    PlatformShortcut(KeyShortcut.Send, enabled = inputFocused && skillKey == null && platformImeSends()) { send() }
                    val onInput: (TextFieldValue) -> Unit = { value ->
                            if (value.text == draft.body) fieldValue = value
                            else if (currentSession() && value.text.length <= MESSAGE_TEXT_LIMIT - (draftText.length - draft.body.length)) {
                                fieldValue = value
                                controller.messages.edit(text = draft.encode(value.text))
                                editingSkill = skillAgent != null && value.selection.collapsed &&
                                    (skillCommand(value.text, value.selection.end) != null ||
                                        (value.text.startsWith('/') && value.selection.end == value.text.length))
                                skillStorageError = false
                            }
                        }
                    MessageCursor(inputValue) { focusModifier, fieldColors ->
                    TextField(
                        inputValue,
                        onInput,
                        Modifier.weight(1f).testTag("message-input").then(focusModifier).onFocusChanged { inputFocused = it.isFocused }
                            .focusRequester(inputFocus).onPreviewKeyEvent { event ->
                            shiftHeld[0] = event.isShiftPressed
                            if (completing && event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                                editingSkill = false
                                return@onPreviewKeyEvent true
                            }
                            if (event.type != KeyEventType.KeyDown || event.isShiftPressed) false
                            else if (skillKey?.invoke(event.key) == true) true
                            else if (!platformSendsOnEnter()) false
                            else when {
                                event.key == Key.Tab && showPredictions && !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed -> {
                                    acceptPrediction(selected.predictions.first())
                                    true
                                }
                                event.key == Key.Enter -> {
                                    if (canSend) send()
                                    true
                                }
                                else -> false
                            }
                        },
                        keyboardOptions = if (skillKey != null) KeyboardOptions(imeAction = ImeAction.Search, platformImeOptions = platformTextImeOptions())
                            else if (platformImeSends()) KeyboardOptions(imeAction = ImeAction.Send, platformImeOptions = platformTextImeOptions())
                            else KeyboardOptions(platformImeOptions = platformTextImeOptions()),
                        keyboardActions = KeyboardActions(onSearch = { skillKey?.invoke(Key.Enter) }, onSend = {
                            if (!shiftHeld[0]) send()
                            else inputValue.selection.let { at ->
                                onInput(TextFieldValue(inputValue.text.replaceRange(at.min, at.max, "\n"), TextRange(at.min + 1)))
                            }
                        }),
                        enabled = !composer.loading,
                        label = { Text(stringResource(Res.string.message_text)) },
                        supportingText = if (composer.draft.text.length >= 18000) { { Text("${composer.draft.text.length}/$MESSAGE_TEXT_LIMIT") } } else null,
                        maxLines = if (skillKey != null) 2 else 6,
                        shape = RoundedCornerShape(24.dp),
                        colors = fieldColors,
                        leadingIcon = {
                            if (omp) {
                                ComposerGestureButton(
                                    selected.key, attachLabel, stringResource(Res.string.shake),
                                    onTap = if (canAttach) ::attach else null,
                                    onHold = if (fraction != null && canShake) { { if (currentSession()) confirmShake = true } } else null,
                                    modifier = Modifier.testTag("composer-attach"),
                                    context = contextLabel,
                                ) {
                                    if (fraction != null) ContextRing(fraction, Modifier.size(34.dp))
                                    Icon(Icons.Default.AttachFile, contentDescription = null,
                                        tint = LocalContentColor.current.let { if (canAttach) it else it.copy(alpha = 0.38f) })
                                }
                            } else {
                                IconButton(onClick = ::attach, enabled = canAttach, modifier = Modifier.semantics { contentDescription = attachLabel }) { Icon(Icons.Default.AttachFile, contentDescription = null) }
                            }
                        },
                        trailingIcon = if (!omp && fraction != null && contextLabel != null) { {
                            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                                ContextRing(fraction, Modifier.size(20.dp).semantics { contentDescription = contextLabel })
                            }
                        } } else null,
                    )
                    }
                    if (startLive != null && LocalDesktopWindow.current != null) {
                        IconButton(onClick = startLive) {
                            Icon(Icons.Default.Mic, contentDescription = stringResource(Res.string.live))
                        }
                    }
                    if (omp || startLive != null) {
                        val colors = IconButtonDefaults.filledIconButtonColors()
                        ComposerGestureButton(
                            selected.key, sendLabel, if (canStop) stopLabel else stringResource(Res.string.live),
                            onTap = if (canSend) ::send else null,
                            onHold = if (canStop) ::stop else startLive,
                            modifier = Modifier.testTag("message-send"),
                        ) {
                            Box(Modifier.size(40.dp).background(
                                if (canSend) colors.containerColor else colors.disabledContainerColor, CircleShape,
                            ), contentAlignment = Alignment.Center) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null,
                                    tint = if (canSend) colors.contentColor else colors.disabledContentColor)
                            }
                            if (canStop) Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(8.dp)
                                .background(MaterialTheme.colorScheme.error, RoundedCornerShape(1.dp)))
                        }
                    } else {
                        if (showStop) {
                            FilledIconButton(
                                onClick = ::stop,
                                enabled = canStop,
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                                modifier = Modifier.semantics { contentDescription = stopLabel },
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null)
                            }
                        }
                        FilledIconButton(onClick = ::send, enabled = canSend, modifier = Modifier.testTag("message-send").semantics { contentDescription = sendLabel }) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null) }
                    }
                }
                }
            }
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
                        AsidePane(controller.asides, api, Modifier.width(asideWidth).fillMaxHeight()) { asidePinned = false }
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
internal fun ComposerGestureButton(
    session: SessionKey,
    tapLabel: String,
    holdLabel: String,
    onTap: (() -> Unit)?,
    onHold: (() -> Unit)?,
    modifier: Modifier = Modifier,
    context: String? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val enabled = onTap != null || onHold != null
    Box(modifier.size(48.dp).semantics(mergeDescendants = true) {}.clearAndSetSemantics {
        role = Role.Button
        contentDescription = if (onTap == null && onHold != null) holdLabel else tapLabel
        if (!enabled) disabled()
        if (onTap != null) onClick(label = tapLabel) { onTap(); true }
        if (onHold != null) onLongClick(label = holdLabel) { onHold(); true }
        if (context != null) stateDescription = context
    }) {
        // Changing the session cancels an in-flight press.
        key(session) {
            Box(Modifier.fillMaxSize().clip(CircleShape).combinedClickable(
                enabled = enabled,
                role = Role.Button,
                // Always recognize a hold, even if it must produce no action.
                onLongClick = { onHold?.invoke() },
                hapticFeedbackEnabled = onHold != null,
                onClick = { onTap?.invoke() },
            ), contentAlignment = Alignment.Center, content = content)
        }
    }
}

@Composable
private fun ContextRing(fraction: Float, modifier: Modifier) {
    val pct = (fraction * 100).toInt()
    val color = when { pct >= 80 -> MaterialTheme.colorScheme.error; pct >= 50 -> warningColor(); else -> MaterialTheme.colorScheme.primary }
    CircularProgressIndicator(
        progress = { fraction },
        modifier = modifier,
        color = color,
        trackColor = MaterialTheme.colorScheme.outlineVariant,
        strokeWidth = 2.5.dp,
    )
}

@Composable
private fun statusLabel(value: String?): String? = when (value?.lowercase()) {
    "idle" -> stringResource(Res.string.status_idle)
    "working", "busy", "running" -> stringResource(Res.string.status_working)
    "waiting" -> stringResource(Res.string.status_waiting)
    "offline", "closed", "stopped" -> stringResource(Res.string.status_closed)
    else -> null
}

/** Galho da árvore sob o avatar do principal (48 dp), menor que ele: linha, avatar de 24 dp, nome e atividade. Tocar abre a conversa para ler. */
@Composable
private fun SubagentBranch(api: HabblaudApi, sub: SubAgent, last: Boolean, onOpen: () -> Unit) {
    val line = MaterialTheme.colorScheme.outlineVariant
    // Altura mínima de 36 dp que cresce com a fonte: fixa, cortava nome e atividade com a fonte aumentada.
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).height(IntrinsicSize.Min).clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.width(40.dp).fillMaxHeight()) {
            val x = 24.dp.toPx(); val mid = size.height / 2; val stroke = 1.5.dp.toPx()
            drawLine(line, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, if (last) mid else size.height), stroke)
            drawLine(line, androidx.compose.ui.geometry.Offset(x, mid), androidx.compose.ui.geometry.Offset(size.width, mid), stroke)
        }
        CharacterAvatar(api, sub.avatar, sub.name, 24.dp)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(if (sub.advisor) stringResource(Res.string.advisor_name, sub.name) else sub.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            sub.activity?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun MessageCursor(value: TextFieldValue, content: @Composable (Modifier, TextFieldColors) -> Unit) {
    val window = LocalDesktopWindow.current
    val colors = pillFieldColors()
    if (window == null || !LocalCursorBlinkEnabled.current) {
        content(Modifier, colors)
        return
    }
    var focused by remember { mutableStateOf(false) }
    val active = focused && window.isWindowFocused && value.selection.collapsed
    var visible by remember(active, value) { mutableStateOf(true) }
    if (active) LaunchedEffect(value) {
        repeat(10) {
            kotlinx.coroutines.delay(500)
            visible = !visible
        }
    }
    // O cursor nativo continua acordando a janela mesmo com a cor transparente.
    CompositionLocalProvider(LocalCursorBlinkEnabled provides false) {
        content(Modifier.onFocusChanged { focused = it.isFocused }, if (visible) colors else colors.copy(cursorColor = Color.Transparent))
    }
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

@Composable
private fun TaskProgressLine(progress: TaskProgress, onClick: () -> Unit) {
    val label = if (progress.current == null) {
        stringResource(Res.string.tasks_progress_count, progress.done, progress.total)
    } else {
        stringResource(Res.string.tasks_progress_current, progress.done, progress.total, progress.current)
    }
    Text(
        label,
        Modifier.fillMaxWidth().testTag("tasks-progress")
            .clickable(onClickLabel = stringResource(Res.string.session_info), role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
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
private fun relativeTime(timestamp: Long, short: Boolean = false): String {
    val minutes = ((uiNowMillis() - timestamp).coerceAtLeast(0) / 60_000)
    return when {
        minutes < 1 -> stringResource(Res.string.time_now)
        minutes < 60 -> stringResource(if (short) Res.string.time_minutes_short else Res.string.time_minutes, minutes)
        minutes < 1440 -> stringResource(if (short) Res.string.time_hours_short else Res.string.time_hours, minutes / 60)
        else -> stringResource(if (short) Res.string.time_days_short else Res.string.time_days, minutes / 1440)
    }
}

@Composable
private fun ChatBanner(message: String, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp), modifier = modifier.fillMaxWidth()) {
        Row(Modifier.testTag("chat-banner").padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

@Composable
private fun ConversationFindBar(query: String, onQuery: (String) -> Unit, hasTerm: Boolean, index: Int, count: Int, previous: () -> Unit, next: () -> Unit, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    val fieldLabel = stringResource(Res.string.find_placeholder)
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextField(
                query,
                onQuery,
                Modifier.weight(1f).focusRequester(focus).onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
                        next()
                        true
                    } else false
                },
                label = { Text(fieldLabel) },
                singleLine = true,
                shape = CircleShape,
                colors = pillFieldColors(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { next() }),
            )
            IconButton(onClick = previous, enabled = count > 0) {
                Icon(Icons.Default.ExpandLess, contentDescription = stringResource(Res.string.find_previous))
            }
            IconButton(onClick = next, enabled = count > 0) {
                Icon(Icons.Default.ExpandMore, contentDescription = stringResource(Res.string.find_next))
            }
            IconButton(onClick = close) {
                Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.search_close))
            }
        }
        Text(
            when {
                !hasTerm -> ""
                count == 0 -> stringResource(Res.string.find_none)
                else -> stringResource(Res.string.find_count, index + 1, count)
            },
            Modifier.padding(start = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** O servidor guarda até 99 respostas por agente (REPLIES_LIMIT): daí para cima o balão mostra "99+". */
private const val REPLIES_SHOWN = 99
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
        val line = raw.trim()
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
                        last?.let { Text(entryTime(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (expanded) SelectionContainer(Modifier.padding(top = 8.dp)) { SelectionCopyHook();
                        if (entry.kind != "tool") {
                            Text(entry.text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontStyle = FontStyle.Italic)
                        } else {
                            // Cada ferramenta do turno: nome, entrada e resultados, na ordem em que rodaram.
                            Column(Modifier.horizontalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                tools.forEach { tool ->
                                    Column {
                                        tool.title?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                                        Text(tool.text, fontFamily = FontFamily.Monospace)
                                        results[tool.id].orEmpty().forEach {
                                            Text(stringResource(Res.string.tool_result))
                                            Text(it.text, fontFamily = FontFamily.Monospace)
                                            if (it.truncated) Text(stringResource(Res.string.result_truncated))
                                        }
                                    }
                                }
                            }
                        }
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
                        Column(Modifier.fillMaxWidth().onGloballyPositioned { headerY = it.positionInWindow().y }.clickable { val before = headerY; keepPlace(before) { headerY }; onExpanded(true) }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (shown == null) Text(stringResource(Res.string.summary_loading), style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else {
                                Text(shown, color = MaterialTheme.colorScheme.onSurface)
                                Text(stringResource(Res.string.summary_label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    } else {
                        if (summarized) Text(stringResource(Res.string.summary_collapse), Modifier.onGloballyPositioned { headerY = it.positionInWindow().y }.clickable { val before = headerY; keepPlace(before) { headerY }; onExpanded(false) }.padding(bottom = 4.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        SelectionContainer { SelectionCopyHook();
                            // retainState: reprocessar o texto mantém a resposta desenhada. Sem isso, cada recomposição
                            // voltava a resposta ao estado "carregando" (poucas linhas) por um quadro, e a lista invertida
                            // pulava milhares de pixels.
                            val markdown = rememberMarkdownState(remember(entry.text) { chatMarkdown(entry.text) }, retainState = true)
                            // Fora da busca, os componentes são os mesmos entre recomposições: o Markdown é pulado, como antes.
                            val plainComponents = remember(api) { conversationMarkdownComponents(api, null) }
                            Markdown(
                                markdown,
                                modifier = Modifier.fillMaxWidth(),
                                colors = markdownColor(text = if (entry.kind == "user") MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface),
                                typography = chatMarkdownTypography(),
                                annotator = if (find != null) conversationMarkdownAnnotator else defaultMarkdownAnnotator,
                                components = if (find != null) conversationMarkdownComponents(api, find) else plainComponents,
                            )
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
                if (text.isNotEmpty()) text.append("\n\n")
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
            if (!model.isNullOrBlank() || !thinking.isNullOrBlank()) InfoSection(Res.string.info_model_section) {
                model?.takeIf { it.isNotBlank() }?.let { InfoLine(Res.string.model_menu, it) }
                thinking?.takeIf { it.isNotBlank() }?.let { InfoLine(Res.string.thinking_menu, thinkingLabel(it)) }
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

/** Lista de tarefas flutuando à direita da conversa, para acompanhar sem abrir as informações da sessão. */
@Composable
private fun TasksPanel(tasks: List<AgentTask>, modifier: Modifier, onClose: () -> Unit) {
    val progress = remember(tasks) { taskProgress(tasks) }
    val phases = remember(tasks) { taskPhases(tasks) }
    BoxWithConstraints(modifier) {
        Surface(Modifier.widthIn(max = minOf(280.dp, maxWidth * 0.7f)).heightIn(max = maxHeight * 0.6f).testTag("tasks-panel"),
            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp, shadowElevation = 6.dp) {
            Column(Modifier.padding(start = 12.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.tasks_title) + (progress?.let { " · " + stringResource(Res.string.tasks_progress_count, it.done, it.total) } ?: ""),
                        Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.files_close), modifier = Modifier.size(18.dp)) }
                }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (phase in phases) {
                        phase.name?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                        for (task in phase.tasks) SessionTaskRow(task)
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionTaskRow(task: AgentTask) {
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
private fun WeeklyQuotaFooter(quotas: List<WeeklyQuota>) {
    if (quotas.isEmpty()) return
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        WeeklyQuotaPanel(quotas)
    }
}

@Composable
private fun WeeklyQuotaPanel(quotas: List<WeeklyQuota>) {
    Column(Modifier.fillMaxWidth().heightIn(max = 96.dp).verticalScroll(rememberScrollState())
        .padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(Res.string.quota_weekly_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val owner = LocalLifecycleOwner.current
        var now by remember { mutableLongStateOf(uiNowMillis()) }
        if (LocalDesktopWindow.current?.isWindowFocused != false) LaunchedEffect(owner) {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    now = uiNowMillis()
                    kotlinx.coroutines.delay(60_000 - now % 60_000)
                }
            }
        }
        quotas.forEach { quota ->
            val alert = quota.exhausted || quota.utilization >= 90
            val color = when {
                alert -> MaterialTheme.colorScheme.error
                quota.utilization >= 70 -> warningColor()
                else -> MaterialTheme.colorScheme.primary
            }
            val percent = "${quota.utilization.roundToInt()}%"
            // Na linha compacta só cabe a data (ou a hora, se renova hoje).
            val resets = quota.resetsAt?.let { stringResource(Res.string.quota_resets, entryTime(it, now).substringBefore(' ')) }
            val projection = quota.projectedPercent(now)
            val estimate = projection?.let { if (it > 100) ">100%" else "${it.roundToInt()}%" }
            val marker = if (projection != null && projection >= 100) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            val spoken = listOfNotNull(quota.label, percent, resets, estimate?.let { stringResource(Res.string.quota_projection, it) }).joinToString(", ")
            Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken }, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(quota.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (resets != null) Text(resets, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                LinearProgressIndicator(
                    progress = { (quota.utilization / 100).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.width(72.dp).height(4.dp).drawWithContent {
                        drawContent()
                        if (projection != null) {
                            val fraction = (projection / 100).toFloat().coerceIn(0f, 1f)
                            val x = size.width * if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) 1f - fraction else fraction
                            drawLine(marker, Offset(x, -4.dp.toPx()), Offset(x, size.height + 4.dp.toPx()), 2.dp.toPx())
                        }
                    },
                    color = color,
                    strokeCap = StrokeCap.Round,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
                Text(percent, Modifier.width(36.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall,
                    color = if (quota.utilization >= 70 || alert) color else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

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
