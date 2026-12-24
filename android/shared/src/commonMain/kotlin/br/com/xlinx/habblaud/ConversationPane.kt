package br.com.xlinx.habblaud

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import br.com.xlinx.habblaud.data.AgentTask
import br.com.xlinx.habblaud.data.ComposerState
import br.com.xlinx.habblaud.data.FindBlock
import br.com.xlinx.habblaud.data.FindLocation
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.ReadingController
import br.com.xlinx.habblaud.data.ReadingPosition
import br.com.xlinx.habblaud.data.ReadingState
import br.com.xlinx.habblaud.data.SessionItem
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.TaskProgress
import br.com.xlinx.habblaud.data.controlPending
import br.com.xlinx.habblaud.data.conversationMatches
import br.com.xlinx.habblaud.data.findMarkdownBlocks
import br.com.xlinx.habblaud.data.initialFindIndex
import br.com.xlinx.habblaud.data.normalizeFindQuery
import br.com.xlinx.habblaud.data.readingIndex
import br.com.xlinx.habblaud.data.stepFindIndex
import br.com.xlinx.habblaud.data.supportsNewSession
import br.com.xlinx.habblaud.data.supportsSessionControl
import br.com.xlinx.habblaud.data.taskPhases
import br.com.xlinx.habblaud.data.taskProgress
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationTopBar(
    selected: SessionItem,
    showBack: Boolean,
    api: HabblaudApi,
    state: ReadingState,
    composer: ComposerState,
    controller: ReadingController,
    callKey: SessionKey?,
    modelShortcuts: List<String?>,
    awaitingCatalog: Boolean,
    availableModels: List<String>,
    catalogError: Boolean,
    onCatalogRetry: () -> Unit,
    onShowInfo: () -> Unit,
    onConfirmNew: () -> Unit,
    dismissSelected: (() -> Unit)?,
    actions: @Composable () -> Unit,
) {
    Column {
        TopAppBar(
            title = {
                val infoLabel = stringResource(Res.string.session_info)
                Row(Modifier.clickable(onClickLabel = infoLabel, onClick = onShowInfo), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CharacterAvatar(api, selected, 36.dp)
                    Column(Modifier.weight(1f)) {
                        Row {
                            Text(selected.title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        val subtitle = listOfNotNull(
                            selected.characterName?.takeIf { it != selected.title },
                            selected.project?.substringAfterLast('/'),
                            selected.model?.takeIf { it.isNotBlank() }?.let(::shortModel),
                            selected.thinking?.takeIf { it.isNotBlank() }?.let { thinkingLabel(it) },
                        ).joinToString(" · ")
                        Text(subtitle, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            },
            navigationIcon = {
                if (showBack) {
                    val backLabel = stringResource(Res.string.back_sessions)
                    IconButton(onClick = controller::close, modifier = Modifier.semantics { contentDescription = backLabel }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            },
            actions = { actions() },
        )
        val agentId = selected.agentId
        val choices = modelShortcutChoices(
            modelShortcuts,
            ompTools(selected.key.provider) && sessionControlsAvailable(selected, state),
            selected.model, selected.thinking, availableModels, composer.controlPending || awaitingCatalog,
        )
        if (agentId != null) {
            // Teclas de atalho do desktop: as mesmas regras dos itens do menu ⋮ (nova sessão e dispensar confirmam).
            val main = !selected.sub
            val canControl = main && callKey != selected.key && sessionControlsAvailable(selected, state) && !composer.loading && !composer.sending
            PlatformShortcut(KeyShortcut.DocumentClose, canControl && selected.key.provider == "omp" && composer.key == selected.key) {
                controller.messages.documentAndClose(agentId)
            }
            PlatformShortcut(
                KeyShortcut.NewSession,
                canControl && !composer.controlPending && supportsSessionControl(selected.key.provider) && supportsNewSession(selected.key.provider),
                onConfirmNew,
            )
            PlatformShortcut(KeyShortcut.Dismiss, dismissSelected != null) { dismissSelected?.invoke() }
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
                            if (catalogError) onCatalogRetry()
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

@Composable
internal fun ColumnScope.ConversationContent(
    selected: SessionItem,
    state: ReadingState,
    composer: ComposerState,
    controller: ReadingController,
    api: HabblaudApi,
    store: LocalStateStore,
    owner: LifecycleOwner,
    scope: CoroutineScope,
    view: String,
    loaded: Boolean,
    summarizeReplies: Boolean,
    findOpen: Boolean,
    findQuery: String,
    onFindQueryChange: (String) -> Unit,
    onCloseFind: () -> Unit,
    conversationVisible: Boolean,
    conversationUriHandler: UriHandler,
    fileDownloader: (String) -> Unit,
    loginRequired: Boolean,
    pickerOpen: Boolean,
    onAttach: () -> Unit,
    onPermissionSession: (SessionItem) -> Unit,
    onUnauthorized: () -> Unit,
) {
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
        withTimeoutOrNull(1_500) {
            snapshotFlow { now() }.collect { position ->
                val delta = before - position
                if (abs(delta) >= 1f) listState.scrollBy(delta)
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
        if (offset > 0 && !userScrolled) withTimeoutOrNull(1_500) {
            fun size() = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target() }?.size
            var last = size()
            while (!userScrolled) {
                delay(120)
                val now = size()
                if (now != null && now == last) break
                last = now
            }
        }
        if (!userScrolled) listState.scrollToItem(target(), offset)
        restored = true
    }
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
        ConversationFindBar(findQuery, onFindQueryChange, findTerm.isNotEmpty(), findIndex, matches.size, { step(-1) }, { step(1) }, onCloseFind)
    }
    state.error?.let { error -> Text(stringResource(readingErrorResource(error)), color = MaterialTheme.colorScheme.error) }
    Spacer(Modifier.height(1.dp))
    if (selected.agentId == null) Text(stringResource(Res.string.history_read_only))
    if (!state.terminalAllowed) Text(stringResource(Res.string.terminal_blocked))
    state.readingError?.let { error ->
        Text(
            stringResource(when (error) { "forbidden" -> Res.string.terminal_blocked; "missing" -> Res.string.reading_missing; "oversize" -> Res.string.reading_oversize; else -> Res.string.reading_offline }),
            color = MaterialTheme.colorScheme.error,
        )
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
                TextButton(onClick = { onPermissionSession(selected) }, modifier = Modifier.testTag("answer-pending-question")) {
                    Text(stringResource(Res.string.permission_answer))
                }
            }
            LazyColumn(
                Modifier.fillMaxSize().then(viewportModifier).nestedScroll(manualScroll).testTag("conversation-list"),
                state = listState,
                reverseLayout = true,
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
            ) {
                // Mantém os índices de busca e restauração mesmo quando a pergunta aparece.
                if (pendingQuestion && rows.isEmpty()) item { answerButton() }
                items(rows.asReversed(), key = { it.entry.id }) { row ->
                    val entry = row.entry
                    val find = findBlocksByEntry[entry.id]?.let { blocks ->
                        val current = entry.id == findId
                        FindRowRender(findTerm, blocks, findLocation.takeIf { current }, findAnchor.takeIf { current })
                    }
                    Column {
                        EntryView(
                            entry, results, row.count, row.tools,
                            recovered = entry.id in recovered,
                            cachedSummary = controller.summary(entry),
                            expanded = entry.id in state.reading.expanded,
                            onExpanded = { controller.expand(selected.key, entry.id, it) },
                            summarize = if (summarizeReplies) { text -> controller.summarize(entry, text) } else null,
                            api = api,
                            find = find,
                        ) { before, now ->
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
        MessageComposer(
            selected = selected,
            state = state,
            composer = composer,
            controller = controller,
            api = api,
            store = store,
            scope = scope,
            loginRequired = loginRequired,
            conversationVisible = conversationVisible,
            findOpen = findOpen,
            pickerOpen = pickerOpen,
            onAttach = onAttach,
            onUnauthorized = onUnauthorized,
            onStickToEnd = ::stickToEnd,
        )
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

@Composable
internal fun ChatBanner(message: String, modifier: Modifier = Modifier) {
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

/** Lista de tarefas flutuando à direita da conversa, para acompanhar sem abrir as informações da sessão. */
@Composable
private fun TasksPanel(tasks: List<AgentTask>, modifier: Modifier, onClose: () -> Unit) {
    val progress = remember(tasks) { taskProgress(tasks) }
    val phases = remember(tasks) { taskPhases(tasks) }
    BoxWithConstraints(modifier) {
        Surface(
            Modifier.widthIn(max = minOf(280.dp, maxWidth * 0.7f)).heightIn(max = maxHeight * 0.6f).testTag("tasks-panel"),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
        ) {
            Column(Modifier.padding(start = 12.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(Res.string.tasks_title) + (progress?.let { " · " + stringResource(Res.string.tasks_progress_count, it.done, it.total) } ?: ""),
                        Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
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
