package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.resources.*
import org.jetbrains.compose.resources.*
import androidx.compose.ui.platform.testTag

import androidx.compose.animation.animateColor
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import br.com.xlinx.habblaud.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import io.ktor.http.encodeURLPathPart

private data class CastChoice(val id: String, val name: String, val avatar: Avatar?, val model: String? = null)
internal data class CastModel(val alias: String, val model: String)
internal data class CastModelCatalog(val runtime: String?, val models: List<CastModel>, val defaultModel: String?) {
    val canChoose: Boolean get() = runtime == "zeroclaw" && models.size > 1
}
internal fun parseCastModelCatalog(body: String): CastModelCatalog {
    val catalog = wireJson.parseToJsonElement(body).jsonObject
    val runtime = catalog.string("provider")?.takeIf { it == "omp" || it == "zeroclaw" }
    val models = if (runtime == "zeroclaw") catalog.objects("models").mapNotNull { entry ->
        val alias = entry.string("alias")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val model = entry.string("model")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        CastModel(alias, model)
    } else emptyList()
    return CastModelCatalog(runtime, models, catalog.string("defaultModel"))
}
internal fun preselectedCastModel(catalog: CastModelCatalog, characterModel: String?): String? =
    catalog.models.firstOrNull { it.alias == characterModel || it.model == characterModel }?.alias
        ?: catalog.defaultModel?.takeIf { alias -> catalog.models.any { it.alias == alias } }

internal fun newCastBody(catalog: CastModelCatalog, character: Boolean, model: String? = null): JsonObject = buildJsonObject {
    if (character) put("mode", "new")
    if (catalog.canChoose && model != null && catalog.models.any { it.alias == model }) put("model", model)
}

internal fun newCommandCodeCastBody(cast: String? = null): JsonObject = buildJsonObject {
    put("runtime", "commandcode")
    if (cast != null) put("cast", cast)
}

internal fun resumeCastBody(session: SessionItem, character: Boolean): JsonObject = buildJsonObject {
    if (character) put("mode", "resume")
    put("room", session.resumeProject)
    put("session", session.key.sessionId)
    put("account", session.key.account)
}

private val sessionIdPattern = Regex("^[0-9a-fA-F][0-9a-fA-F-]{7,199}$")
internal fun canResumeCast(selected: SessionItem?, runtime: String?): Boolean =
    selected != null && selected.agentId == null && supportsSessionControl(selected.key.provider) &&
        selected.key.provider == runtime && selected.key.sessionId.matches(sessionIdPattern) && selected.resumeProject?.startsWith('/') == true

/** Contatos abertos que o servidor aceita dispensar: do elenco ou "Novo", sem pedido em andamento. */
internal fun dismissable(open: List<SessionItem>, castIds: Set<String>, jobs: Map<String, String>): List<SessionItem> =
    open.filter { session ->
        val cast = session.cast
        session.agentId != null && session.castOpened && cast != null &&
            (cast.startsWith(NEW_CAST_PREFIX) || cast in castIds) && jobs[cast] !in listOf("queued", "sent", "waiting")
    }

internal suspend fun pollCastJobs(refresh: Channel<Unit>, poll: suspend () -> Boolean?) {
    while (true) {
        val pending = poll() ?: return
        if (pending) withTimeoutOrNull(5_000) { refresh.receive() } else refresh.receive()
    }
}

internal class CastActions(
    val actions: @Composable () -> Unit,
    val fab: @Composable () -> Unit,
    val status: @Composable () -> Unit,
    val dismissFor: @Composable (SessionItem, () -> Unit) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun castActions(
    api: HabblaudApi, selection: SessionItem?, primary: Boolean, connected: Boolean,
    openSessions: List<SessionItem>, commandCodeAvailable: Boolean, onUnauthorized: () -> Unit,
    onPermission: () -> Unit, resumeRequested: Boolean, onResumeHandled: () -> Unit,
    onStarted: (SessionItem) -> Unit, menu: @Composable (close: () -> Unit, dismissItem: @Composable () -> Unit) -> Unit,
): CastActions {
    val selected = selection?.takeIf { it.key.origin == api.origin }
    val openCast = openSessions.mapNotNull { it.cast }.toSet()
    val latestOpenCast by rememberUpdatedState(openCast)
    val latestSelection by rememberUpdatedState(selected)
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var availability by remember(api) { mutableStateOf("loading") }
    var characters by remember(api) { mutableStateOf(emptyList<CastChoice>()) }
    var jobs by remember(api) { mutableStateOf(emptyMap<String, String>()) }
    var catalog by remember(api) { mutableStateOf(CastModelCatalog(null, emptyList(), null)) }
    val runtime = catalog.runtime
    var dialog by remember(api, selection?.key) { mutableStateOf("") }
    var choice by remember(api, selected?.key) { mutableStateOf<CastChoice?>(null) }
    // Quem o "Dispensar" vai fechar: a conversa aberta, ou o contato escolhido pelo menu da lista.
    var target by remember(api, selection?.key) { mutableStateOf<SessionItem?>(null) }
    var result by remember { mutableStateOf("") }
    // Motivo que o servidor mandou ao recusar (por exemplo "só 1 personagem trabalha por vez: dispense o atual…").
    var resultDetail by remember { mutableStateOf<String?>(null) }
    var pendingSubmission by remember(api) { mutableStateOf(false) }
    var submittedCast by remember { mutableStateOf<String?>(null) }
    // Contato recém-chamado: a conversa dele abre sozinha quando ele entra no escritório.
    var follow by remember(api) { mutableStateOf<String?>(null) }
    LaunchedEffect(follow, openSessions) {
        val id = follow ?: return@LaunchedEffect
        openSessions.firstOrNull { it.cast == id && !it.sub }?.let { follow = null; onStarted(it) }
    }
    var sending by remember { mutableStateOf(false) }
    val refresh = remember(api) { Channel<Unit>(Channel.CONFLATED) }
    LaunchedEffect(selection?.key) { result = "" }
    // O elenco e o catálogo são carregados quando uma ação precisa deles.
    suspend fun loadMembers() {
        characters = wireJson.parseToJsonElement(api.request("/api/cast")).jsonObject.objects("members")
            .filter { it.string("kind") == "main" }.mapNotNull { member ->
                val id = member.string("id") ?: return@mapNotNull null
                val name = member.string("name") ?: return@mapNotNull null
                CastChoice(id, name, parseAvatar(member), member.string("model"))
            }
    }
    suspend fun loadModels() {
        catalog = parseCastModelCatalog(api.request("/api/cast/models"))
    }
    LaunchedEffect(api, connected, lifecycleOwner, primary) {
        if (!connected) { availability = "offline"; catalog = CastModelCatalog(null, emptyList(), null); return@LaunchedEffect }
        var unauthorized = false
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        if (unauthorized) return@repeatOnLifecycle
        // Sem conversa ou filtro neste servidor, só consulte o elenco ao abrir uma linha.
        if (!primary && !pendingSubmission && target == null) refresh.receive()
        pollCastJobs(refresh) {
            val watchedCast = submittedCast.takeIf { pendingSubmission }
            try {
                val jobResponse = wireJson.parseToJsonElement(api.request("/api/cast/jobs")).jsonObject
                availability = if (jobResponse.flag("available")) "available" else "unavailable"
                jobs = jobResponse.objects("jobs").mapNotNull { job ->
                    val id = job.string("cast") ?: return@mapNotNull null
                    val status = job.string("status") ?: return@mapNotNull null
                    id to status
                }.toMap()
                if (watchedCast != null && watchedCast == submittedCast) when (jobs[watchedCast]) {
                    "done" -> { pendingSubmission = false; if (result == "pending") result = "done" }
                    "failed" -> { pendingSubmission = false; if (result == "pending") result = "failed"; follow = null }
                    null -> { pendingSubmission = false; if (result == "pending") result = "unknown" }
                }
                pendingSubmission || jobs.values.any { it in listOf("queued", "sent", "waiting") }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.status == 401) { unauthorized = true; catalog = CastModelCatalog(null, emptyList(), null); characters = emptyList(); onUnauthorized(); return@pollCastJobs null }
                availability = if (e is ApiException && e.status == 403) "forbidden" else "offline"
                pendingSubmission || jobs.values.any { it in listOf("queued", "sent", "waiting") }
            }
        }
        }
    }
    fun submit(path: String, body: JsonObject, followStart: Boolean = false) {
        if (sending) return
        sending = true; result = ""; resultDetail = null
        scope.launch {
            try {
                val response = wireJson.parseToJsonElement(api.request(path, body)).jsonObject
                submittedCast = (response["job"] as? JsonObject)?.string("cast")
                if (followStart) follow = submittedCast
                pendingSubmission = submittedCast != null
                result = if (pendingSubmission) "pending" else "unknown"; dialog = ""; refresh.trySend(Unit)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.status == 401) onUnauthorized()
                resultDetail = (e as? ApiException)?.takeIf { it.status in 400..499 && it.status != 401 }?.detail?.takeIf { it.isNotBlank() }
                result = when {
                    e is ApiException && e.status == 409 -> "busy"
                    e is ApiException && e.status == 403 -> "forbidden"
                    e is ApiException && e.status in 400..499 -> "failed"
                    else -> "unknown"
                }
                dialog = ""; refresh.trySend(Unit)
            } finally { sending = false }
        }
    }
    fun start(member: CastChoice?, model: String? = null) {
        submit(if (member == null) "/api/cast/new" else "/api/cast/${member.id.encodeURLPathPart()}/start", newCastBody(catalog, member != null, model), followStart = true)
    }
    fun chooseStart(member: CastChoice?) {
        choice = member
        if (catalog.canChoose) dialog = "start-model" else start(member)
    }
    fun resumeWith(member: CastChoice?) {
        val session = latestSelection ?: return
        if (!canResumeCast(session, catalog.runtime)) return
        val path = if (member == null) "/api/cast/new" else "/api/cast/${member.id.encodeURLPathPart()}/start"
        submit(path, resumeCastBody(session, member != null))
    }
    val current = selected?.cast?.let { id -> characters.find { it.id == id } }
    // Quem foi chamado como "Novo" não está no elenco: o pedido e o Dispensar seguem pelo id `novo-…` do agente.
    val newAgent = selected?.cast?.startsWith(NEW_CAST_PREFIX) == true
    val activeJob = selected?.cast?.takeIf { current != null || newAgent }?.let { jobs[it] in listOf("queued", "sent", "waiting") } == true
    // Só quem está livre (sem agente aberto nem pedido em andamento), como a reserva da web: o servidor recusaria os outros.
    fun isFree(member: CastChoice, open: Set<String>) =
        member.id !in open && jobs[member.id] !in listOf("queued", "sent", "waiting")
    val free = characters.filter { isFree(it, openCast) }
    // Qualquer personagem livre pode continuar a conversa omp encerrada; o dono vem primeiro.
    val resumeChoices = free.sortedByDescending { it == current }
    // "Novo" também retoma: o ▶ não depende de haver personagem livre.
    LaunchedEffect(resumeRequested, connected, availability) {
        if (!resumeRequested || (connected && availability == "loading")) return@LaunchedEffect
        if (connected && availability == "available" && !sending) dialog = "resume-check"
        onResumeHandled()
    }
    LaunchedEffect(api, connected, selected?.key) {
        if (!resumeRequested && connected && selected != null && selected.agentId == null && supportsSessionControl(selected.key.provider)) {
            try { loadModels() } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.status == 401) onUnauthorized()
            }
        }
    }
    val resume = canResumeCast(selected, runtime)
    val checkingCast = dialog == "start-check" || dialog == "resume-check" || dialog == "commandcode-check"
    LaunchedEffect(api, connected, selected?.key, dialog) {
        if (!checkingCast) return@LaunchedEffect
        if (!connected) { dialog = ""; return@LaunchedEffect }
        val commandCode = dialog == "commandcode-check"
        val starting = dialog == "start-check" || commandCode
        val castLoaded = try {
            if (!commandCode) loadModels()
            loadMembers()
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is ApiException && e.status == 401) onUnauthorized()
            false
        }
        if (commandCode && !castLoaded) {
            dialog = ""; resultDetail = null; result = "failed"
        } else if (availability != "available" || (!starting && !canResumeCast(latestSelection, catalog.runtime))) {
            dialog = ""
        } else if (castLoaded && characters.none { isFree(it, latestOpenCast) }) {
            // Sem personagem livre começa direto.
            dialog = ""
            if (commandCode) submit("/api/cast/new", newCommandCodeCastBody(), followStart = true)
            else if (starting) start(null) else resumeWith(null)
        } else {
            dialog = if (commandCode) "commandcode-start" else if (starting) "start" else "resume-select"
        }
    }
    val dismiss = selected?.agentId != null && selected.castOpened && (current != null || newAgent)
    val actions: @Composable () -> Unit = {
        var open by remember(selected?.key) { mutableStateOf(false) }
        val canResume = availability == "available" && resume
        val hasPermission = selected?.permission == true
        // Uma atualização não deve mover a âncora do menu aberto.
        val showResume = if (open) remember { canResume } else canResume
        val showPermission = if (open) remember { hasPermission } else hasPermission
        if (showResume) ActionIcon(Res.string.cast_resume, Icons.Default.PlayArrow, canResume && !sending && !checkingCast) { dialog = "resume-check" }
        if (showPermission) PermissionAttentionButton(selected?.permissionQuestion == true) { if (hasPermission) onPermission() }
        if (selected != null) Box {
            val menuLabel = stringResource(Res.string.menu)
            IconButton(onClick = { open = true; refresh.trySend(Unit) }) { Icon(Icons.Default.MoreVert, contentDescription = menuLabel) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                LaunchedEffect(api) {
                    try { loadMembers() } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (e is ApiException && e.status == 401) onUnauthorized()
                    }
                }
                val canDismiss = availability == "available" && dismiss
                val showDismiss = dismiss
                // A tela decide onde o "Dispensar" entra: só na página principal do menu, não nos submenus.
                menu({ open = false }) {
                    if (showDismiss) DropdownMenuItem(
                        text = { Text(stringResource(Res.string.cast_dismiss)) },
                        leadingIcon = { Icon(Icons.Default.ExitToApp, contentDescription = null) },
                        enabled = canDismiss && !sending && !activeJob,
                        onClick = { open = false; target = selected; dialog = "dismiss" },
                    )
                }
            }
        }
    }
    val fab: @Composable () -> Unit = {
        if (availability == "available") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Command Code usa o mesmo seletor de personagens livres.
            if (commandCodeAvailable) {
                val ccLabel = stringResource(Res.string.new_commandcode)
                TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text(ccLabel) } }, state = rememberTooltipState()) {
                    FloatingActionButton(onClick = { if (!sending && !checkingCast) { result = ""; resultDetail = null; dialog = "commandcode-check" } }) {
                        Box {
                            Icon(painterResource(Res.drawable.ic_person_add), contentDescription = ccLabel)
                            Text("$", Modifier.align(Alignment.BottomEnd).offset(x = 6.dp, y = 6.dp), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            val label = stringResource(Res.string.cast_start)
            TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
                FloatingActionButton(onClick = { if (!sending && !checkingCast) { choice = null; dialog = "start-check" } }) { Icon(painterResource(Res.drawable.ic_person_add), contentDescription = label) }
            }
            }
        }
    }
    val status: @Composable () -> Unit = {
        if (availability == "available" && activeJob) Text(stringResource(Res.string.cast_pending), style = MaterialTheme.typography.bodySmall)
        else if (primary && (availability == "unavailable" || availability == "forbidden")) Text(stringResource(if (availability == "forbidden") Res.string.cast_forbidden else Res.string.cast_unavailable), style = MaterialTheme.typography.bodySmall)
        if (result.isNotEmpty()) Text(resultDetail?.takeIf { result == "busy" || result == "failed" || result == "forbidden" } ?: stringResource(when (result) { "pending" -> Res.string.cast_pending; "done" -> Res.string.cast_done; "busy" -> Res.string.cast_busy; "forbidden" -> Res.string.cast_forbidden; "failed" -> Res.string.cast_failed; else -> Res.string.cast_unknown }), style = MaterialTheme.typography.bodySmall)
    }
    val candidates = dismissable(openSessions, characters.map { it.id }.toSet(), jobs)
    fun currentDismissTarget(): SessionItem? {
        val requested = target ?: return null
        if (!connected || availability != "available") return null
        return candidates.firstOrNull { it.key == requested.key && it.agentId == requested.agentId }
    }
    val dismissTarget = currentDismissTarget()
    LaunchedEffect(dialog, dismissTarget) {
        if (dialog == "dismiss" && dismissTarget == null) { dialog = ""; target = null }
    }
    // Item do menu de cada sessão na lista: dispensar aquele contato sem abrir a conversa.
    val dismissFor: @Composable (session: SessionItem, close: () -> Unit) -> Unit = { session, close ->
        LaunchedEffect(api, session.key, connected) {
            if (!connected) return@LaunchedEffect
            refresh.trySend(Unit)
            try { loadMembers() } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.status == 401) onUnauthorized()
            }
        }
        if (connected && availability == "available" && candidates.any { it.key == session.key && it.agentId == session.agentId }) DropdownMenuItem(
            modifier = Modifier.testTag("cast-dismiss-row"),
            text = { Text(stringResource(Res.string.cast_dismiss)) },
            leadingIcon = { Icon(Icons.Default.ExitToApp, contentDescription = null) },
            enabled = !sending,
            onClick = { close(); target = session; dialog = "dismiss" },
        )
    }
    if (dialog == "start" || dialog == "commandcode-start") AlertDialog(onDismissRequest = { dialog = "" }, title = { Text(stringResource(Res.string.cast_select_character)) }, text = {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            // "Novo": agente fora do elenco, com nome e visual sorteados pelo servidor.
            val newLabel = stringResource(Res.string.cast_new)
            Row(Modifier.fillMaxWidth().clickable(enabled = !sending) {
                if (dialog == "commandcode-start") submit("/api/cast/new", newCommandCodeCastBody(), followStart = true) else chooseStart(null)
            }.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(painterResource(Res.drawable.ic_person_add), contentDescription = null) }
                Text(newLabel)
            }
            free.forEach { member ->
                Row(Modifier.fillMaxWidth().clickable(enabled = !sending) {
                    if (dialog == "commandcode-start") submit("/api/cast/new", newCommandCodeCastBody(member.id), followStart = true) else chooseStart(member)
                }.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CharacterAvatar(api, member.avatar, member.name, 40.dp)
                    Text(member.name)
                }
            }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = { dialog = "" }) { Text(stringResource(Res.string.cancel)) } })
    if (dialog == "start-model") AlertDialog(onDismissRequest = { dialog = "" }, title = { Text(stringResource(Res.string.role_pick_model)) }, text = {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            val preselected = preselectedCastModel(catalog, choice?.model)
            catalog.models.forEach { model ->
                val selectedModel = model.alias == preselected
                Row(Modifier.fillMaxWidth().selectable(selected = selectedModel, enabled = !sending, role = Role.RadioButton, onClick = {
                    start(choice, model.alias)
                }).padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RadioButton(selected = selectedModel, onClick = null, enabled = !sending)
                    Text(modelLabel(model.model))
                }
            }
        }
    }, confirmButton = {}, dismissButton = {
        TextButton(onClick = { dialog = "start" }) { Text(stringResource(Res.string.back)) }
        TextButton(onClick = { dialog = "" }) { Text(stringResource(Res.string.cancel)) }
    })
    if (dialog == "resume-select") AlertDialog(onDismissRequest = { dialog = "" }, title = { Text(stringResource(Res.string.cast_select_character)) }, text = {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            // "Novo": agente fora do elenco, com nome e visual sorteados pelo servidor, retoma a conversa.
            val newLabel = stringResource(Res.string.cast_new)
            Row(Modifier.fillMaxWidth().clickable(enabled = resume && !sending, role = Role.Button) { resumeWith(null) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(painterResource(Res.drawable.ic_person_add), contentDescription = null) }
                Text(newLabel)
            }
            resumeChoices.forEach { member ->
                Row(Modifier.fillMaxWidth().clickable(enabled = resume && !sending, role = Role.Button) { resumeWith(member) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CharacterAvatar(api, member.avatar, member.name, 40.dp)
                    Text(member.name)
                }
            }
            if (sending) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = { dialog = "" }) { Text(stringResource(Res.string.cancel)) } })
    if (dialog == "dismiss" && dismissTarget != null) AlertDialog(onDismissRequest = { dialog = "" }, title = { Text(stringResource(Res.string.cast_dismiss)) }, text = {
        Text(listOf(dismissTarget.characterName ?: dismissTarget.title, stringResource(Res.string.cast_dismiss_confirm)).joinToString("\n"))
    }, confirmButton = {
        TextButton(enabled = !sending, onClick = {
            val id = currentDismissTarget()?.agentId
            if (id == null) { dialog = ""; target = null }
            else submit("/api/agents/${id.encodeURLPathPart()}/dismiss", buildJsonObject {})
        }) { Text(stringResource(Res.string.cast_confirm)) }
    }, dismissButton = { TextButton(onClick = { dialog = "" }) { Text(stringResource(Res.string.cancel)) } })
    return CastActions(actions, fab, status, dismissFor)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionIcon(labelId: StringResource, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    val label = stringResource(labelId)
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        IconButton(onClick = onClick, enabled = enabled) { Icon(icon, contentDescription = label) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PermissionAttentionButton(question: Boolean, onClick: () -> Unit) {
    val color = if (animationsEnabled()) {
        val transition = rememberInfiniteTransition(label = "permission")
        val animated by transition.animateColor(Color(0xFF984000), Color(0xFFB44C00), infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "permission color")
        animated
    } else Color(0xFF984000)
    val label = stringResource(if (question) Res.string.permission_answer else Res.string.permission_approve)
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(), tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        FilledIconButton(onClick = onClick, colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White)) {
            Icon(painterResource(if (question) Res.drawable.ic_help else Res.drawable.ic_verified_user), contentDescription = label)
        }
    }
}
