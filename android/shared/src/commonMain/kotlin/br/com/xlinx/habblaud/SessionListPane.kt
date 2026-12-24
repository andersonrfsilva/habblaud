package br.com.xlinx.habblaud

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.ReadingController
import br.com.xlinx.habblaud.data.ReadingState
import br.com.xlinx.habblaud.data.RecentFooter
import br.com.xlinx.habblaud.data.RecentLoad
import br.com.xlinx.habblaud.data.SessionItem
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.SessionMarks
import br.com.xlinx.habblaud.data.SessionSearchHit
import br.com.xlinx.habblaud.data.SubAgent
import br.com.xlinx.habblaud.data.WeeklyQuota
import br.com.xlinx.habblaud.data.markedSessions
import br.com.xlinx.habblaud.data.serverLabel
import br.com.xlinx.habblaud.data.subSession
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/** O servidor guarda até 99 respostas por agente (REPLIES_LIMIT): daí para cima o balão mostra "99+". */
private const val REPLIES_SHOWN = 99

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionListTopBar(
    state: ReadingState,
    searchOpen: Boolean,
    onSearchToggle: () -> Unit,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    liveCall: LiveCall?,
    controllers: Map<String, ReadingController>,
    states: Map<String, ReadingState>,
    needsLogin: Set<String>,
    reloadingSessions: Boolean,
    recentPageLoading: Boolean,
    onOpen: (SessionItem) -> Unit,
    onReloadSessions: () -> Unit,
    onFilesOpen: () -> Unit,
    onNotesOpen: () -> Unit,
    onSettingsOpen: () -> Unit,
    onLogin: (String?) -> Unit,
) {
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
                        .let { if (canReconnect) it.clickable(onClick = onReloadSessions) else it }
                        .semantics { contentDescription = statusLabel },
                )
            }
        },
        actions = {
            IconButton(
                onClick = onSearchToggle,
                modifier = Modifier.testTag("session-search-toggle"),
            ) {
                Icon(Icons.Default.Search, contentDescription = stringResource(Res.string.search_sessions))
            }
            Box {
                val menuLabel = stringResource(Res.string.menu)
                IconButton(onClick = { onMenuExpandedChange(true) }, modifier = Modifier.testTag("list-menu").semantics { contentDescription = menuLabel }) {
                    Icon(Icons.Default.MoreVert, contentDescription = null)
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { onMenuExpandedChange(false) }, modifier = Modifier.heightIn(max = MENU_MAX_HEIGHT)) {
                    liveCall?.takeIf { it.item.key.origin in controllers && it.item.key.origin !in needsLogin }?.let { call ->
                        DropdownMenuItem(text = { Text(stringResource(Res.string.live_return)) }, onClick = {
                            onMenuExpandedChange(false)
                            val item = states.getValue(call.item.key.origin).sessions.firstOrNull { it.key == call.item.key }
                            onOpen(item ?: call.item)
                        })
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.deliveries_refresh)) },
                        enabled = !reloadingSessions && !recentPageLoading,
                        onClick = { onMenuExpandedChange(false); onReloadSessions() },
                    )
                    DropdownMenuItem(modifier = Modifier.testTag("files-menu"), text = { Text(stringResource(Res.string.files_title)) }, onClick = { onMenuExpandedChange(false); onFilesOpen() })
                    DropdownMenuItem(text = { Text(stringResource(Res.string.notes_title)) }, onClick = { onMenuExpandedChange(false); onNotesOpen() })
                    DropdownMenuItem(text = { Text(stringResource(Res.string.settings)) }, onClick = { onMenuExpandedChange(false); onSettingsOpen() })
                    DropdownMenuItem(modifier = Modifier.testTag("add-server"), text = { Text(stringResource(Res.string.add_server)) }, onClick = { onMenuExpandedChange(false); onLogin(null) })
                }
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColumnScope.SessionListContent(
    state: ReadingState,
    highlight: Boolean,
    apis: Map<String, HabblaudApi>,
    controllers: Map<String, ReadingController>,
    states: Map<String, ReadingState>,
    needsLogin: Set<String>,
    filter: String?,
    onFilterChange: (String?) -> Unit,
    selected: SessionItem?,
    sessionTab: Int,
    onSessionTabChange: (Int) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    searchOpen: Boolean,
    onSearchOpenChange: (Boolean) -> Unit,
    visibleHits: Map<SessionKey, SessionSearchHit>,
    sessionsList: LazyListState,
    sessionsTop: Array<String?>,
    sessionsTopSteps: MutableMap<String, Int>,
    recentPage: RecentLoad,
    recentFooter: RecentFooter,
    reloadingSessions: Boolean,
    liveCall: LiveCall?,
    callKey: SessionKey?,
    scope: CoroutineScope,
    onReloadSessions: () -> Unit,
    onLoadMoreRecent: () -> Unit,
    onOpen: (SessionItem) -> Unit,
    onResumeRequest: (SessionKey) -> Unit,
    onPermissionSession: (SessionItem) -> Unit,
    onLogin: (String?) -> Unit,
    onUnauthorized: (String) -> Unit,
    dismissItem: @Composable (SessionItem, () -> Unit) -> Unit,
) {
    val recent = sessionTab != 0
    val favoritesOnly = sessionTab == 2
    needsLogin.forEach { origin ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(serverLabel(origin), Modifier.weight(1f))
            TextButton(modifier = Modifier.testTag("relogin:$origin"), onClick = { onLogin(origin) }) { Text(stringResource(Res.string.relogin)) }
        }
    }
    states.forEach { (origin, serverState) ->
        (serverState.error ?: "network".takeIf {
            serverState.recentRefreshFailed && !recentPage.loading && !recentPage.failed
        })?.let {
            Text((if (apis.size > 1) serverLabel(origin) + ": " else "") + stringResource(readingErrorResource(it)), color = MaterialTheme.colorScheme.error)
        }
    }
    if (apis.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(modifier = Modifier.testTag("server-filter:all"), selected = filter == null, onClick = { onFilterChange(null) }, label = { Text(stringResource(Res.string.filter_all)) })
        apis.keys.forEach { origin ->
            FilterChip(modifier = Modifier.testTag("server-filter:${serverLabel(origin)}"), selected = filter == origin, onClick = { onFilterChange(origin) }, label = { Text(serverLabel(origin)) }, leadingIcon = {
                val connection = if (origin in needsLogin) "offline" else states[origin]?.connection
                val color = statusDotColor(connection)
                val label = stringResource(statusLabelResource(connection))
                Box(Modifier.size(10.dp).background(color, CircleShape).semantics { contentDescription = label })
            })
        }
    }
    // Trocar de aba volta ao topo, com a busca escondida.
    fun showTab(index: Int) {
        onSessionTabChange(index)
        if (query.isEmpty()) {
            onSearchOpenChange(false)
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
            query, onQueryChange,
            Modifier.fillMaxWidth().focusRequester(focus).testTag("session-search"),
            placeholder = { Text(stringResource(Res.string.search_sessions)) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                val closeLabel = stringResource(Res.string.search_close)
                IconButton(onClick = { onQueryChange(""); onSearchOpenChange(false) }, modifier = Modifier.semantics { contentDescription = closeLabel }) {
                    Icon(Icons.Default.Close, contentDescription = null)
                }
            },
            singleLine = true,
            shape = CircleShape,
            colors = pillFieldColors(),
        )
    }
    PullToRefreshBox(isRefreshing = reloadingSessions, onRefresh = onReloadSessions, modifier = Modifier.fillMaxSize()) {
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
                        TextButton(onClick = { onQueryChange("") }) { Text(stringResource(Res.string.search_clear)) }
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
                        Row(
                            Modifier.fillMaxWidth()
                                .testTag("session-row:${session.key.provider}:${session.key.sessionId}")
                                .then(if (highlight && selected?.key == session.key) Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp)) else Modifier)
                                .combinedClickable(
                                    onLongClickLabel = stringResource(Res.string.menu),
                                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); marksMenu = true },
                                ) { onOpen(session) }
                                .padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                CharacterAvatar(apis.getValue(session.key.origin), session, 48.dp)
                                if (liveCall != null && callKey == session.key) {
                                    LiveAvatarBadge(liveCall.phase, Modifier.align(Alignment.BottomEnd))
                                } else if (recent && canResumeCast(session, resumeRuntimes[session.key.origin])) {
                                    IconButton(onClick = { onOpen(session); onResumeRequest(session.key) }, modifier = Modifier.fillMaxSize()) {
                                        Icon(
                                            Icons.Default.PlayArrow, stringResource(Res.string.cast_resume) + ": " + session.title,
                                            Modifier.size(30.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape).padding(3.dp),
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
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
                                    Text(
                                        listOfNotNull(
                                            session.characterName?.takeIf { it != session.title },
                        commandCodeTag(session.key.provider),
                                            session.project?.substringAfterLast('/'),
                                            session.model?.takeIf { it.isNotBlank() }?.let(::shortModel),
                                            session.thinking?.takeIf { it.isNotBlank() }?.let { thinkingLabel(it) },
                                            serverLabel(session.key.origin).takeIf { apis.size > 1 && filter == null },
                                        ).joinToString(" · "),
                                        modifier = Modifier.weight(1f).then(if (apis.size > 1 && filter == null) Modifier.testTag("session-server:${serverLabel(session.key.origin)}") else Modifier),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = weight,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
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
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (session.permission) TextButton(onClick = { onPermissionSession(session) }) { Text(stringResource(Res.string.permission_pending), color = MaterialTheme.colorScheme.error) }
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
                            dismissItem(session) { marksMenu = false }
                        }
                    }
                    // Subagentes e advisors pendurados no principal enquanto trabalham; somem sozinhos quando terminam.
                    session.subagents.forEachIndexed { i, sub -> SubagentBranch(apis.getValue(session.key.origin), sub, last = i == session.subagents.lastIndex) { onOpen(subSession(session, sub)) } }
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
                        TextButton(onClick = onLoadMoreRecent, enabled = !recentPage.loading && !reloadingSessions, modifier = Modifier.testTag("recent-load-more")) {
                            Text(stringResource(if (recentPage.loading) Res.string.recent_loading_more else Res.string.recent_load_more))
                        }
                    }
                }
            }
        }
    }
}

/** Galho da árvore sob o avatar do principal (48 dp), menor que ele: linha, avatar de 24 dp, nome e atividade. Tocar abre a conversa para ler. */
@Composable
private fun SubagentBranch(api: HabblaudApi, sub: SubAgent, last: Boolean, onOpen: () -> Unit) {
    val line = MaterialTheme.colorScheme.outlineVariant
    // Altura mínima de 36 dp que cresce com a fonte: fixa, cortava nome e atividade com a fonte aumentada.
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).height(androidx.compose.foundation.layout.IntrinsicSize.Min).clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.width(40.dp).fillMaxHeight()) {
            val x = 24.dp.toPx(); val mid = size.height / 2; val stroke = 1.5.dp.toPx()
            drawLine(line, Offset(x, 0f), Offset(x, if (last) mid else size.height), stroke)
            drawLine(line, Offset(x, mid), Offset(size.width, mid), stroke)
        }
        CharacterAvatar(api, sub.avatar, sub.name, 24.dp)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(if (sub.advisor) stringResource(Res.string.advisor_name, sub.name) else sub.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            sub.activity?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
internal fun WeeklyQuotaFooter(quotas: List<WeeklyQuota>) {
    if (quotas.isEmpty()) return
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        WeeklyQuotaPanel(quotas)
    }
}

@Composable
private fun WeeklyQuotaPanel(quotas: List<WeeklyQuota>) {
    Column(
        Modifier.fillMaxWidth().heightIn(max = 96.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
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
                            val x = size.width * if (layoutDirection == LayoutDirection.Rtl) 1f - fraction else fraction
                            drawLine(marker, Offset(x, -4.dp.toPx()), Offset(x, size.height + 4.dp.toPx()), 2.dp.toPx())
                        }
                    },
                    color = color,
                    strokeCap = StrokeCap.Round,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
                Text(
                    percent, Modifier.width(36.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall,
                    color = if (quota.utilization >= 70 || alert) color else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Só o Command Code se identifica no subtítulo da lista e no cabeçalho. */
internal fun commandCodeTag(provider: String?): String? = "Command Code".takeIf { provider == "commandcode" }
