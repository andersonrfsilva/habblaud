package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.resources.*
import org.jetbrains.compose.resources.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.*
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.model.rememberMarkdownState

/**
 * Bate-papo paralelo (server/asides): perguntas ao agente do omp sobre o que ele está fazendo, sem interromper nem
 * entrar na conversa dele. Mostra uma conversa por vez; o seletor troca entre as da sessão ou abre uma nova.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AsideSheet(asides: AsideController, api: HabblaudApi, commandCode: Boolean, onClose: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        AsideContent(asides, api, commandCode, Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().imePadding().padding(horizontal = 16.dp))
    }
}

/** Desktop: o mesmo bate-papo num painel fixo ao lado da conversa; ao abrir, o cursor já está na pergunta. */
@Composable
internal fun AsidePane(asides: AsideController, api: HabblaudApi, commandCode: Boolean, modifier: Modifier, onClose: () -> Unit) {
    Surface(modifier.testTag("aside-pane"), color = MaterialTheme.colorScheme.surface) {
        AsideContent(asides, api, commandCode, Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 8.dp), focusOnOpen = true) {
            // IconButton/TextButton do Material3 buscam o pai na semântica e derrubaram o app no desktop quando o nó já
            // estava desligado (IllegalStateException "visitAncestors called on an unattached node"); clickable não busca.
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.aside_close))
            }
        }
    }
}

@Composable
private fun AsideContent(asides: AsideController, api: HabblaudApi, commandCode: Boolean, modifier: Modifier, focusOnOpen: Boolean = false, actions: @Composable () -> Unit = {}) {
    val state by asides.state.collectAsState()
    val topic = state.topic
    val turns = topic?.turns.orEmpty()
    val list = rememberLazyListState()
    var following by remember(topic?.id) { mutableStateOf(true) }
    var autoScrolling by remember { mutableStateOf(false) }
    LaunchedEffect(list, topic?.id) {
        var wasScrolling = false
        snapshotFlow { Triple(list.isScrollInProgress, autoScrolling, list.canScrollForward) }.collect { (scrolling, automatic, canScroll) ->
            if (!automatic && (scrolling || wasScrolling)) following = !canScroll
            wasScrolling = scrolling && !automatic
        }
    }
    // Acompanha o fim enquanto o usuário o acompanha: pergunta nova, resposta crescendo e markdown que mede depois.
    // Observa a lista, não o tamanho do texto, e encosta no fim sem animação. animateScrollToItem(…, Int.MAX_VALUE)
    // estourava a conta do deslocamento e a lista não saía do lugar.
    LaunchedEffect(list, topic?.id) {
        snapshotFlow { following && list.canScrollForward && !list.isScrollInProgress }.collect { behind ->
            // A mudança pode chegar no meio de uma medição; rolar só no quadro seguinte, se ainda fizer sentido.
            withFrameNanos { }
            if (!behind || !following || !list.canScrollForward || list.isScrollInProgress) return@collect
            autoScrolling = true
            try { list.scrollBy(100_000f) }
            finally { autoScrolling = false }
        }
    }
    var draft by remember { mutableStateOf("") }
    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var focusNew by remember { mutableIntStateOf(if (focusOnOpen) 1 else 0) }
    // "Nova conversa": o cursor vai para a pergunta depois que o menu fecha (senão o menu devolve o foco ao botão).
    LaunchedEffect(focusNew) {
        if (focusNew == 0) return@LaunchedEffect
        withFrameNanos { }
        inputFocus.requestFocus()
        keyboard?.show()
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(Res.string.aside_title), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(if (commandCode) Res.string.aside_hint_commandcode else Res.string.aside_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TopicPicker(state, asides) { focusNew++ }
                actions()
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val error = state.error
                when {
                    state.loading && state.topics.isEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    error != null && state.topics.isEmpty() -> Column(
                        Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (error == "network") stringResource(Res.string.reading_offline) else error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            stringResource(Res.string.files_retry),
                            Modifier.clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button, onClick = asides::retry).padding(horizontal = 12.dp, vertical = 10.dp),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    turns.isEmpty() -> Text(stringResource(Res.string.aside_empty), Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> LazyColumn(Modifier.fillMaxSize().testTag("aside-turns"), state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(turns, key = { it.id }) { AsideTurnView(it, api, commandCode) }
                    }
                }
            }
            if (state.topics.isNotEmpty()) state.error?.let { Text(if (it == "network") stringResource(Res.string.reading_offline) else it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            val busy = turns.any { it.running }
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                var overLimit by remember(state.agentId, topic?.id, draft) { mutableStateOf(false) }
                val canSend = draft.isNotBlank() && !busy && !state.sending
                fun send() {
                    if (!canSend) return
                    val sent = draft
                    asides.ask(sent) { if (draft == sent) draft = "" }
                    following = true
                }
                // iPad/Mac: o Return do teclado físico chega pelo AppDelegate, como no campo de mensagem.
                var inputFocused by remember { mutableStateOf(false) }
                PlatformShortcut(KeyShortcut.Send, enabled = inputFocused && platformImeSends()) { send() }
                TextField(
                    draft, { if (it.length <= ASIDE_QUESTION_MAX) draft = it else overLimit = true },
                    Modifier.weight(1f).testTag("aside-input").onFocusChanged { inputFocused = it.isFocused }
                        .focusRequester(inputFocus).onPreviewKeyEvent { event ->
                            val enter = platformSendsOnEnter() && event.type == KeyEventType.KeyDown && !event.isShiftPressed &&
                                (event.key == Key.Enter || event.key == Key.NumPadEnter)
                            if (enter) send()
                            enter
                        },
                    keyboardOptions = KeyboardOptions(platformImeOptions = platformTextImeOptions()),
                    placeholder = { Text(stringResource(Res.string.aside_input)) },
                    supportingText = if (overLimit) { { Text(stringResource(Res.string.text_limit, ASIDE_QUESTION_MAX)) } } else null,
                    isError = overLimit,
                    maxLines = 4, shape = RoundedCornerShape(24.dp), colors = pillFieldColors(),
                )
                if (busy) {
                    val stopLabel = stringResource(Res.string.aside_stop)
                    FilledIconButton(onClick = asides::cancel, modifier = Modifier.semantics { contentDescription = stopLabel }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                    }
                } else {
                    val sendLabel = stringResource(Res.string.aside_send)
                    FilledIconButton(onClick = ::send, enabled = canSend, modifier = Modifier.testTag("aside-send").semantics { contentDescription = sendLabel }) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                    }
                }
            }
    }
}

/** Seletor das conversas da sessão (a primeira pergunta e a hora) e "Nova conversa". */
@Composable
private fun TopicPicker(state: AsideState, asides: AsideController, onNew: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        val label = stringResource(Res.string.aside_topics)
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = label }) {
            Text(stringResource(Res.string.aside_topics_count, state.topics.size))
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = MENU_MAX_HEIGHT)) {
            DropdownMenuItem(text = { Text(stringResource(Res.string.aside_new)) }, leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) }, onClick = { asides.startNew(); open = false; onNew() })
            state.topics.forEach { topic ->
                val first = topic.turns.firstOrNull()?.question.orEmpty().replace(Regex("\\s+"), " ").trim()
                DropdownMenuItem(
                    text = { Text("$first · ${entryTime(topic.createdAt)}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { RadioButton(selected = topic.id == state.topic?.id, onClick = null) },
                    onClick = { asides.choose(topic.id); open = false },
                )
            }
        }
    }
}

@Composable
private fun AsideTurnView(turn: AsideTurn, api: HabblaudApi, commandCode: Boolean) {
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(Modifier.align(Alignment.End).fillMaxWidth(0.85f), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            SelectionContainer { SelectionCopyHook(); Text(turn.question, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onPrimaryContainer) }
        }
        if (turn.answer.isNotEmpty()) SelectionContainer { SelectionCopyHook();
            // retainState: sem ele, cada trecho novo volta ao estado "carregando" e derruba a seleção.
            Markdown(rememberMarkdownState(remember(turn.answer) { chatMarkdown(turn.answer) }, retainState = true, flavour = chatFlavour), modifier = Modifier.fillMaxWidth(), colors = markdownColor(text = MaterialTheme.colorScheme.onSurface), typography = chatMarkdownTypography(), components = remember(api) { conversationMarkdownComponents(api, null) })
        }
        if (turn.answer.isNotEmpty()) MarkdownImages(turn.answer, api)
        // Sem TextButton: item de lista reciclado fica desligado e a semântica do Material3 quebra (ver AsidePane).
        if (turn.answer.isNotEmpty()) Text(stringResource(Res.string.copy),
            Modifier.align(Alignment.End).clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button) { clipboard.setText(AnnotatedString(turn.answer)) }.padding(horizontal = 12.dp, vertical = 10.dp),
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        val status = when (turn.status) {
            "queued" -> stringResource(if (commandCode) Res.string.aside_queued_commandcode else Res.string.aside_queued)
            "running" -> if (turn.answer.isEmpty()) stringResource(Res.string.aside_thinking) else null
            "cancelled" -> stringResource(Res.string.aside_cancelled)
            "failed" -> stringResource(Res.string.aside_failed, turn.error.orEmpty())
            else -> null
        }
        status?.let {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (turn.running) Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                Text(it, style = MaterialTheme.typography.labelMedium, color = if (turn.status == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
