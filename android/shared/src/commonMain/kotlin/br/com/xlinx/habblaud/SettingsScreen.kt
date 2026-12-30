package br.com.xlinx.habblaud

import kotlin.math.roundToInt
import androidx.compose.runtime.saveable.rememberSaveable
import br.com.xlinx.habblaud.data.roleModelGroups
import br.com.xlinx.habblaud.data.modelsByPrice
import br.com.xlinx.habblaud.data.usd
import br.com.xlinx.habblaud.data.ModelPrice
import br.com.xlinx.habblaud.resources.*
import org.jetbrains.compose.resources.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import br.com.xlinx.habblaud.data.AccountQuota
import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.NetworkDiagnostics
import br.com.xlinx.habblaud.data.UsageLimit
import br.com.xlinx.habblaud.data.WINDOW_FIVE_HOUR
import br.com.xlinx.habblaud.data.WINDOW_SEVEN_DAY
import br.com.xlinx.habblaud.data.WINDOW_SEVEN_DAY_OPUS
import br.com.xlinx.habblaud.data.WINDOW_SEVEN_DAY_SONNET
import br.com.xlinx.habblaud.data.EDITABLE_ROLES
import br.com.xlinx.habblaud.data.PRESET_NAME
import br.com.xlinx.habblaud.data.RolePreset
import br.com.xlinx.habblaud.data.activePreset
import br.com.xlinx.habblaud.data.parseRolePresets
import br.com.xlinx.habblaud.data.MODEL_SHORTCUT_SLOTS
import br.com.xlinx.habblaud.data.ROLE_MODEL
import br.com.xlinx.habblaud.data.joinRole
import br.com.xlinx.habblaud.data.parseAccounts
import br.com.xlinx.habblaud.data.modelLabel
import br.com.xlinx.habblaud.data.modelOptionLabel
import br.com.xlinx.habblaud.data.modelPickerGroups
import br.com.xlinx.habblaud.data.providerLabel
import br.com.xlinx.habblaud.data.snapshotModels
import br.com.xlinx.habblaud.data.parseModelCatalog
import br.com.xlinx.habblaud.data.splitRole
import br.com.xlinx.habblaud.data.string
import br.com.xlinx.habblaud.data.wireJson
import br.com.xlinx.habblaud.data.serverLabel
import br.com.xlinx.habblaud.data.messageDelivery
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

internal fun catalogRuntime(body: String): String? =
    wireJson.parseToJsonElement(body).jsonObject.string("provider")?.takeIf { it == "omp" || it == "zeroclaw" }
internal fun summaryAvailable(summaryHttp: Boolean, roles: Map<String, String>?) = summaryHttp || roles?.get("tiny") != null
internal fun httpSummaryAvailable(body: String): Boolean =
    wireJson.parseToJsonElement(body).jsonObject["summaryHttp"]?.toString() == "true"

/** O que esta conexão pode fazer; `null` = o servidor não informou o campo (versão antiga). */
internal data class ServerAccess(
    val reading: Boolean?,
    val messaging: Boolean?,
    val guard: Boolean?,
    val permissions: Boolean?,
    val files: Boolean?,
)

internal fun serverAccess(body: String): ServerAccess {
    val fields = wireJson.parseToJsonElement(body).jsonObject
    fun flag(name: String): Boolean? = when (fields[name]?.toString()) {
        "true" -> true
        "false" -> false
        else -> null
    }
    return ServerAccess(flag("terminal"), flag("messages"), flag("messageSessionGuard"), flag("permissions"), flag("files"))
}

/** Envio só conta como liberado com as duas flags; mensagens ligadas sem a proteção é incompatibilidade. */
internal fun messagingState(access: ServerAccess): String = when {
    access.messaging == null -> "unknown"
    access.messaging == false -> "blocked"
    access.guard == true -> "allowed"
    else -> "guard"
}

/** Configurações do aparelho. Visualização e modo de envio aqui são o padrão; cada sessão lembra a própria escolha. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(apis: Map<String, HabblaudApi>, store: LocalStateStore, onClose: () -> Unit, onLogin: (String?) -> Unit, onLogout: (String) -> Unit) {
    val notificationsPlatform = LocalNotificationPlatform.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var origin by remember { mutableStateOf(apis.keys.first()) }
    LaunchedEffect(apis.keys) { if (origin !in apis) origin = apis.keys.first() }
    val api = apis[origin] ?: apis.values.first()
    val scope = rememberCoroutineScope()
    val theme by store.theme.collectAsState(initial = null)
    val summarize by store.summarize.collectAsState(initial = null)
    var view by remember { mutableStateOf<String?>(null) }
    var deliver by remember { mutableStateOf<String?>(null) }
    var notifications by remember { mutableStateOf<Boolean?>(null) }
    var notificationsDeliverable by remember { mutableStateOf(false) }
    var notificationsPending by remember { mutableStateOf(false) }
    var notificationStorageError by remember { mutableStateOf(false) }
    val notificationRules by remember(store) { store.notificationRules.catch { notificationStorageError = true } }.collectAsState(initial = null)
    suspend fun saveNotificationPreference(enabled: Boolean): Boolean = try {
        store.setNotificationsEnabled(enabled)
        notificationStorageError = false
        true
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        notificationStorageError = true
        false
    }
    LaunchedEffect(Unit) {
        view = store.defaultView(); deliver = store.deliverAs()
        try {
            notifications = store.notificationsEnabled()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            notificationStorageError = true
        }
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            notificationsDeliverable = notificationsPlatform.deliverable()
        }
    }
    // Cotas: o servidor manda o uso das contas no snapshot; recarrega a cada minuto enquanto a tela está aberta.
    var quotas by remember(origin) { mutableStateOf<List<AccountQuota>?>(null) }
    var quotaError by remember(origin) { mutableStateOf(false) }
    // Modelos que os agentes omp abertos anunciam: são as opções do seletor dos papéis.
    var models by remember(origin) { mutableStateOf(emptyList<String>()) }
    var modelsVersion by remember(api) { mutableStateOf<String?>(null) }
    var runtime by remember(api) { mutableStateOf<String?>(null) }
    var summaryHttp by remember(api) { mutableStateOf(false) }
    var authenticated by remember(api) { mutableStateOf(true) }
    var access by remember(api) { mutableStateOf<ServerAccess?>(null) }
    var accessError by remember(api) { mutableStateOf(false) }
    LaunchedEffect(api, authenticated, lifecycleOwner) {
        if (!authenticated) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                access = serverAccess(api.access())
                accessError = false
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.status == 401) authenticated = false
                else accessError = true
            }
        }
    }
    LaunchedEffect(api, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (!authenticated) return@repeatOnLifecycle
            while (true) {
                try {
                    runtime = catalogRuntime(api.request("/api/cast/models"))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (e is ApiException && e.status in listOf(401, 403, 404)) {
                        runtime = null
                        if (e.status == 401) { authenticated = false; summaryHttp = false; quotas = null; models = emptyList(); return@repeatOnLifecycle }
                    }
                    // Uma falha de transporte não muda o provedor nem deve fechar o seletor aberto.
                }
                try {
                    summaryHttp = httpSummaryAvailable(api.request("/api/health"))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (e is ApiException && e.status in listOf(401, 403, 404)) summaryHttp = false
                    if (e is ApiException && e.status == 401) { authenticated = false; runtime = null; quotas = null; models = emptyList(); return@repeatOnLifecycle }
                }
                delay(10_000)
            }
        }
    }
    LaunchedEffect(api, authenticated, lifecycleOwner) {
        var unauthorized = false
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        if (unauthorized) return@repeatOnLifecycle
        if (!authenticated) return@repeatOnLifecycle
        while (true) {
            try {
                val snapshot = api.request("/api/snapshot?view=settings")
                quotas = parseAccounts(snapshot)
                val version = wireJson.parseToJsonElement(snapshot).jsonObject.string("modelCatalog")
                if (version == null) {
                    models = snapshotModels(snapshot)
                    modelsVersion = null
                } else if (version != modelsVersion) {
                    models = emptyList()
                    modelsVersion = null
                    val catalog = parseModelCatalog(api.request("/api/model-catalog"))
                    if (catalog.version == version) {
                        models = catalog.models
                        modelsVersion = version
                    }
                }
                quotaError = false
            }
            catch (e: Exception) { if (e is CancellationException) throw e; if (e is ApiException && e.status == 401) { unauthorized = true; authenticated = false; runtime = null; summaryHttp = false; quotas = null; models = emptyList(); return@repeatOnLifecycle }; quotaError = true }
            delay(60_000)
        }
        }
    }
    // Papéis do omp (global): o auxiliar do host lê e grava o modelRoles; recarrega enquanto a tela está aberta.
    var roles by remember(origin) { mutableStateOf<Map<String, String>?>(null) }
    var presets by remember(origin) { mutableStateOf<Map<String, RolePreset>?>(null) }
    var rolesStatus by remember(origin) { mutableStateOf("loading") }
    var rolesPending by remember(origin) { mutableStateOf(false) }
    var rolesRefresh by remember(origin) { mutableIntStateOf(0) }
    LaunchedEffect(api, authenticated, runtime, rolesRefresh, lifecycleOwner) {
        if (!ompTools(runtime) || !authenticated) { roles = null; rolesPending = false; return@LaunchedEffect }
        var unauthorized = false
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        if (unauthorized) return@repeatOnLifecycle
        while (true) {
            try {
                val r = wireJson.parseToJsonElement(api.request("/api/cast/roles")).jsonObject
                val reported = r["roles"] as? JsonObject
                if (reported != null) roles = EDITABLE_ROLES.mapNotNull { role -> reported.string(role)?.let { role to it } }.toMap()
                parseRolePresets(r["presets"])?.let { presets = it }
                rolesPending = r["pending"]?.toString() == "true"
                rolesStatus = when {
                    r["available"]?.toString() != "true" -> "unavailable"
                    roles == null -> "loading"
                    else -> "available"
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.status == 401) { unauthorized = true; authenticated = false; runtime = null; summaryHttp = false; roles = null; return@repeatOnLifecycle }
                // Falha passageira com papéis já lidos: mantém a lista na tela e tenta de novo na próxima rodada.
                if (e is ApiException && e.status == 403) rolesStatus = "forbidden" else if (roles == null) rolesStatus = "error"
            }
            delay(if (rolesPending) 1_500 else 10_000)
        }
        }
    }
    var editingRole by remember(origin) { mutableStateOf<String?>(null) }
    LaunchedEffect(runtime, authenticated) { if (!ompTools(runtime) || !authenticated) editingRole = null }
    var rolesError by remember(origin) { mutableStateOf(false) }
    var submittingRole by remember(origin) { mutableStateOf(false) }
    fun saveRole(role: String, value: String) {
        if (!ompTools(runtime) || !authenticated || submittingRole) return
        rolesError = false; submittingRole = true
        scope.launch {
            try {
                api.request("/api/cast/roles", buildJsonObject { put("roles", buildJsonObject { put(role, value) }) })
                rolesPending = true; editingRole = null; rolesRefresh++
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                rolesError = true
                if (e is ApiException && e.status == 401) { authenticated = false; runtime = null; summaryHttp = false; roles = null }
            } finally { submittingRole = false }
        }
    }
    // Presets (`/preset` do omp): aplicar, salvar os papéis atuais ou apagar, gravados pelo auxiliar no config global.
    var openPreset by remember(origin) { mutableStateOf<String?>(null) }
    var savingPreset by remember(origin) { mutableStateOf(false) }
    var presetError by remember(origin) { mutableStateOf(false) }
    var submittingPreset by remember(origin) { mutableStateOf(false) }
    fun presetAction(action: String, name: String) {
        if (!ompTools(runtime) || !authenticated || submittingPreset) return
        presetError = false; submittingPreset = true
        scope.launch {
            try {
                api.request("/api/cast/roles", buildJsonObject { put("preset", buildJsonObject { put("action", action); put("name", name) }) })
                rolesPending = true; openPreset = null; savingPreset = false; rolesRefresh++
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                presetError = true
                if (e is ApiException && e.status == 401) { authenticated = false; runtime = null; summaryHttp = false; roles = null }
            } finally { submittingPreset = false }
        }
    }
    // Retenção zero do Command Code (servidor): a opção só aparece quando GET /api/cast/commandcode responde 200.
    var commandcode by remember(api) { mutableStateOf<CommandCodeSettings?>(null) }
    var commandcodeSaving by remember(api) { mutableStateOf(emptySet<CommandCodeOption>()) }
    var commandcodeErrors by remember(api) { mutableStateOf(emptyMap<CommandCodeOption, String>()) }
    LaunchedEffect(api, authenticated, lifecycleOwner) {
        if (!authenticated) { commandcode = null; return@LaunchedEffect }
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (commandcodeSaving.isNotEmpty()) return@repeatOnLifecycle
            try {
                val loaded = loadCommandCodeSettings(api::request)
                // Uma gravação iniciada durante a leitura é mais nova que ela.
                if (commandcodeSaving.isEmpty()) commandcode = loaded
            }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.status == 401) { authenticated = false; commandcode = null }
                // Falha de transporte: mantém o que já estava na tela.
            }
        }
    }
    fun saveCommandCode(option: CommandCodeOption, save: suspend () -> Unit) {
        if (option in commandcodeSaving || commandcode == null) return
        commandcodeErrors = commandcodeErrors - option
        commandcodeSaving = commandcodeSaving + option
        scope.launch {
            try {
                save()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                commandcodeErrors = commandcodeErrors + (option to (e as? ApiException)?.detail.orEmpty())
                if (e is ApiException && e.status == 401) authenticated = false
            } finally { commandcodeSaving = commandcodeSaving - option }
        }
    }
    fun toggleCommandCode(option: CommandCodeOption, on: Boolean) = saveCommandCode(option) {
        saveCommandCodeOption(api::request, option, on, { commandcode }) { commandcode = it }
    }
    fun chooseSuggestionModel(model: SuggestionModel) = saveCommandCode(CommandCodeOption.Model) {
        saveCommandCodeModel(api::request, model, { commandcode }) { commandcode = it }
    }
    var shortcutError by remember { mutableStateOf(false) }
    var editingShortcut by remember { mutableStateOf<Int?>(null) }
    var savingShortcut by remember { mutableStateOf(false) }
    val shortcuts by remember(store) { store.modelShortcuts.catch { shortcutError = true } }.collectAsState(initial = null)
    fun saveShortcut(slot: Int, value: String?) {
        if (savingShortcut) return
        shortcutError = false
        savingShortcut = true
        scope.launch {
            try {
                store.setModelShortcut(slot, value)
                editingShortcut = null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                shortcutError = true
            } finally { savingShortcut = false }
        }
    }
    val themes = listOf("system" to Res.string.theme_system, "light" to Res.string.theme_light, "dark" to Res.string.theme_dark)
    var selectedPage by rememberSaveable { mutableStateOf<String?>(null) }
    val pages = SettingsPage.entries.filter { it != SettingsPage.Notifications || notificationsPlatform.available }
    val version = appVersion()
    val notificationsOn = notifications == true && notificationsDeliverable
    val mainModel = roles?.get("default")?.let { splitRole(it).first }?.let { modelLabel(it) }
    val highestUse = quotas?.flatMap { account -> account.groups.flatMap { it.limits } }?.mapNotNull { it.utilization }?.maxOrNull()

    @Composable
    fun summary(page: SettingsPage): String? = when (page) {
        SettingsPage.Chat -> themes.firstOrNull { it.first == theme }?.let { stringResource(it.second) }
        SettingsPage.Notifications -> notifications?.let { stringResource(if (notificationsOn) Res.string.settings_on else Res.string.settings_off) }
        SettingsPage.Voice -> stringResource(Res.string.settings_page_voice_hint)
        SettingsPage.Models -> mainModel ?: stringResource(Res.string.settings_page_models_hint)
        SettingsPage.Usage -> highestUse?.let { stringResource(Res.string.settings_usage_max, "${it.roundToInt()}%") }
        SettingsPage.Server -> serverLabel(origin)
        SettingsPage.About -> version.takeIf { it.isNotEmpty() }?.let { stringResource(Res.string.settings_version, it) }
    }

    @Composable
    fun ServerPicker() {
        if (apis.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            apis.keys.forEach { server -> FilterChip(selected = origin == server, onClick = { origin = server }, label = { Text(serverLabel(server)) }) }
        }
    }

    @Composable
    fun ChatPage() {
        SettingsGroup(Res.string.settings_appearance) {
            theme?.let { current -> ChoiceRow(themes.map { it.first to stringResource(it.second) }, current) { scope.launch { store.setTheme(it) } } }
        }
        SettingsGroup(Res.string.settings_view_default) {
            view?.let { current ->
                ChoiceRow(listOf("all" to stringResource(Res.string.view_all), "prompts" to stringResource(Res.string.view_prompts), "no_tools" to stringResource(Res.string.view_no_tools)), current) {
                    view = it; scope.launch { store.setDefaultView(it) }
                }
            }
        }
        SettingsGroup(Res.string.settings_deliver_default, footer = stringResource(Res.string.settings_per_session)) {
            deliver?.let { current ->
                listOf("aside" to Res.string.deliver_aside, "followUp" to Res.string.deliver_follow_up, "steer" to Res.string.deliver_steer).filter { it.first in deliveryModes(runtime) }.forEach { (value, label) ->
                    RadioRow(stringResource(label), messageDelivery(runtime, current) == value) { deliver = value; scope.launch { store.setDeliverAs(value) } }
                }
            }
        }
    }

    @Composable
    fun NotificationsPage() {
        SettingsGroup {
            notifications?.let { saved ->
                val on = saved && notificationsDeliverable
                SwitchRow(stringResource(Res.string.settings_notify_agents), on, enabled = !notificationsPending) {
                    notificationsPending = true
                    scope.launch {
                        // A vigilância lê a preferência ao iniciar, então a gravação precisa terminar primeiro.
                        if (!saveNotificationPreference(!on)) {
                            notificationsPending = false
                            return@launch
                        }
                        notificationsPlatform.setEnabledFromSettings(!on) { started ->
                            notifications = started
                            notificationsDeliverable = notificationsPlatform.deliverable()
                            if (!on && !started) {
                                scope.launch {
                                    saveNotificationPreference(false)
                                    notificationsPending = false
                                }
                            } else notificationsPending = false
                        }
                    }
                }
                // iPad/Mac: a recusa ao ligar grava a preferência como desligada; o aviso segue a resposta do sistema.
                if (!notificationsDeliverable && (saved || notificationsPlatform.whileOpenOnly)) Hint(notificationsPlatform.blockedHint)
                notificationRules?.let { (permission, done, minTurn) ->
                    SwitchRow(stringResource(Res.string.settings_notify_permission), permission, enabled = on) { scope.launch { store.setNotifyEvents(!permission, done) } }
                    SwitchRow(stringResource(Res.string.settings_notify_done), done, enabled = on) { scope.launch { store.setNotifyEvents(permission, !done) } }
                    SwitchRow(stringResource(Res.string.settings_notify_min_turn), minTurn, enabled = on && done) { scope.launch { store.setNotifyMinTurn(!minTurn) } }
                }
            }
            if (notificationStorageError) Hint(Res.string.storage_error)
            if (notificationStorageError) Hint(Res.string.storage_error)
        }
        if (!notificationsPlatform.whileOpenOnly) SettingsGroup {
            ActionRow(stringResource(Res.string.background_settings), onClick = notificationsPlatform.openBackgroundSettings)
        }
    }

    @Composable
    fun ModelsPage() {
        ServerPicker()
        // Sem modelo escolhido para o papel Tiny não há resumo (o servidor recusa): o interruptor fica desligado.
        val hasTiny = authenticated && summaryAvailable(summaryHttp, roles.takeIf { ompTools(runtime) })
        SettingsGroup(Res.string.settings_summaries, footer = stringResource(if (hasTiny) Res.string.settings_summarize_hint else if (ompTools(runtime)) Res.string.settings_summarize_needs_tiny else Res.string.settings_summarize_unavailable)) {
            summarize?.let { on -> SwitchRow(stringResource(Res.string.settings_summarize), on && hasTiny, enabled = hasTiny) { scope.launch { store.setSummarize(!on) } } }
        }

        if (ompTools(runtime) && authenticated) {
            val loaded = rolesStatus != "loading" && rolesStatus != "forbidden" && rolesStatus != "error"
            SettingsGroup(Res.string.settings_roles, footer = stringResource(Res.string.roles_hint).takeIf { loaded }) {
                when (rolesStatus) {
                    "loading" -> Hint(Res.string.quota_loading)
                    "forbidden" -> Hint(Res.string.cast_forbidden)
                    "error" -> Hint(Res.string.roles_load_error)
                    else -> {
                        EDITABLE_ROLES.forEach { role ->
                            ModelSettingRow(stringResource(roleLabel(role)), roles?.get(role), Res.string.role_default,
                                enabled = rolesStatus == "available" && !rolesPending && !submittingRole) {
                                rolesError = false; editingRole = role
                            }
                        }
                        if (rolesStatus == "unavailable") Hint(Res.string.cast_unavailable)
                        if (rolesPending) Hint(Res.string.roles_saving)
                        if (rolesError) Hint(Res.string.roles_error)
                    }
                }
            }
            if (loaded) SettingsGroup(Res.string.settings_presets, footer = stringResource(Res.string.presets_hint)) {
                val canEditPresets = rolesStatus == "available" && !rolesPending && !submittingPreset
                val active = activePreset(roles, presets)
                if (presets.isNullOrEmpty()) Hint(Res.string.presets_empty)
                presets?.forEach { (name, preset) ->
                    val count = pluralStringResource(Res.plurals.preset_roles, preset.roles.size, preset.roles.size)
                    val detail = listOfNotNull(count, preset.thinking?.let { thinkingLabel(it) }, stringResource(Res.string.preset_active).takeIf { name == active }).joinToString(" · ")
                    Column(Modifier.fillMaxWidth().clickable(enabled = canEditPresets, role = Role.Button) { presetError = false; openPreset = name }
                        .padding(horizontal = 16.dp, vertical = 10.dp).testTag("preset-$name")) {
                        Text(name, style = MaterialTheme.typography.bodyLarge)
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(stringResource(Res.string.preset_save_current), Modifier.fillMaxWidth().clickable(enabled = canEditPresets && roles != null, role = Role.Button) { presetError = false; savingPreset = true }
                    .padding(horizontal = 16.dp, vertical = 12.dp).testTag("preset-save"), color = if (canEditPresets) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f), style = MaterialTheme.typography.labelLarge)
                if (presetError) Hint(Res.string.preset_error)
            }
            openPreset?.let { name -> presets?.get(name)?.let { preset ->
                AlertDialog(onDismissRequest = { if (!submittingPreset) openPreset = null }, title = { Text(name) },
                    text = {
                        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (presetError) Text(stringResource(Res.string.preset_error), color = MaterialTheme.colorScheme.error)
                            EDITABLE_ROLES.forEach { role -> preset.roles[role]?.let { value ->
                                val (model, level) = splitRole(value)
                                Column {
                                    Text(stringResource(roleLabel(role)), style = MaterialTheme.typography.labelLarge)
                                    Text(if (level == null) modelLabel(model) else "${modelLabel(model)} · ${thinkingLabel(level)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            } }
                            preset.thinking?.let { Text(stringResource(Res.string.preset_thinking, thinkingLabel(it)), style = MaterialTheme.typography.bodySmall) }
                        }
                    },
                    confirmButton = { TextButton(onClick = { presetAction("apply", name) }, enabled = !submittingPreset) { Text(stringResource(Res.string.preset_apply)) } },
                    dismissButton = {
                        Row {
                            TextButton(onClick = { presetAction("delete", name) }, enabled = !submittingPreset) { Text(stringResource(Res.string.preset_delete), color = MaterialTheme.colorScheme.error) }
                            TextButton(onClick = { openPreset = null }, enabled = !submittingPreset) { Text(stringResource(Res.string.cancel)) }
                        }
                    })
            } }
            if (savingPreset) {
                var name by remember { mutableStateOf(activePreset(roles, presets) ?: "") }
                val valid = PRESET_NAME.matches(name)
                AlertDialog(onDismissRequest = { if (!submittingPreset) savingPreset = false }, title = { Text(stringResource(Res.string.preset_save_current)) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (presetError) Text(stringResource(Res.string.preset_error), color = MaterialTheme.colorScheme.error)
                            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth().testTag("preset-name"), label = { Text(stringResource(Res.string.preset_name)) }, singleLine = true,
                                isError = name.isNotEmpty() && !valid)
                            when {
                                name.isNotEmpty() && !valid -> Text(stringResource(Res.string.preset_name_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                presets?.containsKey(name) == true -> Text(stringResource(Res.string.preset_replaces), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { presetAction("save", name) }, enabled = valid && !submittingPreset) { Text(stringResource(Res.string.preset_save)) } },
                    dismissButton = { TextButton(onClick = { savingPreset = false }, enabled = !submittingPreset) { Text(stringResource(Res.string.cancel)) } })
            }
            editingRole?.let { role ->
                RoleDialog(
                    stringResource(roleLabel(role)), roles?.get(role), models,
                    saveError = Res.string.roles_error.takeIf { rolesError },
                    savingMessage = Res.string.roles_saving.takeIf { submittingRole },
                    onDismiss = { if (!submittingRole) editingRole = null },
                ) { value -> saveRole(role, value) }
            }
        }

        commandcode?.let { settings ->
            CommandCodeBlock(settings, commandcodeSaving, commandcodeErrors, ::toggleCommandCode, ::chooseSuggestionModel)
        }

        val savedShortcuts = shortcuts
        SettingsGroup(Res.string.settings_model_shortcuts, footer = stringResource(Res.string.model_shortcuts_hint)) {
            MODEL_SHORTCUT_SLOTS.forEach { slot ->
                ModelSettingRow(stringResource(Res.string.model_shortcut_n, slot + 1), savedShortcuts?.get(slot),
                    Res.string.model_shortcut_empty, enabled = savedShortcuts != null && !savingShortcut) {
                    shortcutError = false
                    editingShortcut = slot
                }
            }
            if (shortcutError && editingShortcut == null) Hint(Res.string.storage_error)
        }
        editingShortcut?.let { slot ->
            val current = savedShortcuts?.get(slot)
            RoleDialog(
                stringResource(Res.string.model_shortcut_n, slot + 1), current, models,
                saveError = Res.string.storage_error.takeIf { shortcutError },
                onDismiss = { if (!savingShortcut) { editingShortcut = null; shortcutError = false } },
                onClear = if (current == null) null else { { saveShortcut(slot, null) } },
            ) { value -> saveShortcut(slot, value) }
        }
    }

    @Composable
    fun UsagePage() {
        ServerPicker()
        when {
            quotas == null -> SettingsGroup { Hint(if (quotaError) Res.string.quota_error else Res.string.quota_loading) }
            quotas!!.isEmpty() -> SettingsGroup { Hint(Res.string.quota_none) }
            else -> quotas!!.forEach { QuotaCard(it) }
        }
        if (quotas != null && quotaError) Hint(Res.string.quota_error)
    }

    @Composable
    fun ServerPage() {
        SettingsGroup(Res.string.settings_server) {
            apis.keys.forEach { server ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(serverLabel(server), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = { onLogout(server) }) { Text(stringResource(Res.string.logout), color = MaterialTheme.colorScheme.error) }
                }
            }
            ActionRow(stringResource(Res.string.add_server)) { onLogin(null) }
        }
        ServerPicker()
        SettingsGroup(Res.string.access_title) {
            val selectedAccess = access
            when {
                !authenticated -> Hint(Res.string.access_login_required)
                accessError -> Hint(Res.string.access_unavailable)
                selectedAccess == null -> Hint(Res.string.access_loading)
                else -> ServerAccessDetails(selectedAccess)
            }
        }
    }

    @Composable
    fun AboutPage() {
        val clipboard = LocalClipboardManager.current
        var diagnosticsNotice by remember { mutableStateOf<StringResource?>(null) }
        SettingsGroup {
            if (version.isNotEmpty()) Text(stringResource(Res.string.settings_version, version), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
            LocalAppUpdateUi.current?.settings?.invoke()
            ActionRow(stringResource(Res.string.settings_copy_network_diagnostics)) {
                val report = NetworkDiagnostics.format()
                if (report.isBlank()) {
                    diagnosticsNotice = Res.string.settings_network_diagnostics_empty
                } else {
                    clipboard.setText(AnnotatedString(report))
                    diagnosticsNotice = Res.string.settings_network_diagnostics_copied
                }
            }
            diagnosticsNotice?.let { Hint(it) }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 720.dp
        val shown = pages.firstOrNull { it.name == selectedPage } ?: if (wide) pages.first() else null
        val back = { if (!wide && selectedPage != null) selectedPage = null else onClose() }
        PlatformBackHandler(onBack = back)
        Scaffold(topBar = {
            TopAppBar(title = { Text(stringResource(if (wide || shown == null) Res.string.settings else shown.title)) },
                navigationIcon = { val label = stringResource(Res.string.back); IconButton(onClick = back, modifier = Modifier.semantics { contentDescription = label }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) } },
            )
        }) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide) {
                    Column(Modifier.width(272.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        pages.forEach { page ->
                            NavigationDrawerItem(label = { Text(stringResource(page.title)) }, selected = page == shown, onClick = { selectedPage = page.name },
                                icon = { Icon(page.icon, contentDescription = null) }, modifier = Modifier.testTag("settings-page-${page.name}"))
                        }
                    }
                    VerticalDivider()
                }
                // Cada página começa no topo: a rolagem de uma não passa para a outra.
                key(shown) {
                    Box(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            when (shown) {
                                null -> SettingsGroup {
                                    pages.forEach { page -> PageRow(page, summary(page)) { selectedPage = page.name } }
                                }
                                SettingsPage.Chat -> ChatPage()
                                SettingsPage.Notifications -> NotificationsPage()
                                SettingsPage.Voice -> { ServerPicker(); SettingsGroup { LiveVoiceSettings(api) } }
                                SettingsPage.Models -> ModelsPage()
                                SettingsPage.Usage -> UsagePage()
                                SettingsPage.Server -> ServerPage()
                                SettingsPage.About -> AboutPage()
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Bloco do Command Code: retenção zero, sugestões e o modelo delas. */
@Composable
internal fun CommandCodeBlock(
    settings: CommandCodeSettings,
    saving: Set<CommandCodeOption>,
    errors: Map<CommandCodeOption, String>,
    onToggle: (CommandCodeOption, Boolean) -> Unit,
    onChooseModel: (SuggestionModel) -> Unit,
) = SettingsGroup(Res.string.settings_commandcode) {
    @Composable
    fun Failure(option: CommandCodeOption, fallback: StringResource) {
        errors[option]?.let { Hint(it.ifBlank { stringResource(fallback) }) }
    }
    SwitchRow(stringResource(Res.string.settings_commandcode_zdr), settings.zdr, enabled = CommandCodeOption.Zdr !in saving) {
        onToggle(CommandCodeOption.Zdr, !settings.zdr)
    }
    Hint(Res.string.settings_commandcode_zdr_hint)
    Failure(CommandCodeOption.Zdr, Res.string.settings_commandcode_zdr_error)
    val on = settings.suggestions ?: return@SettingsGroup
    SwitchRow(stringResource(Res.string.settings_commandcode_suggestions), on, enabled = CommandCodeOption.Suggestions !in saving) {
        onToggle(CommandCodeOption.Suggestions, !on)
    }
    Hint(Res.string.settings_commandcode_suggestions_hint)
    Failure(CommandCodeOption.Suggestions, Res.string.settings_commandcode_suggestions_error)
    val model = settings.model
    val now = settings.models.firstOrNull { it.id == model?.id }
    // O aviso de preço com os valores fica junto da linha do modelo.
    val priceDetail = settings.blocked == "price" && model != null
    if (!priceDetail) suggestionsBlockedReason(settings.blocked)?.let { Hint(it) }
    if (model == null) return@SettingsGroup
    var picking by remember { mutableStateOf(false) }
    val enabled = CommandCodeOption.Model !in saving
    Column(
        Modifier.fillMaxWidth().testTag("suggestion-model").clickable(enabled = enabled, role = Role.Button) { picking = true }
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(stringResource(Res.string.suggestions_model), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(Res.string.suggestions_model_ceiling, modelLabel(model.id), priceText(model)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (priceDetail) Text(
            if (now != null) stringResource(Res.string.suggestions_price_rose, priceText(now), priceText(model))
            else stringResource(Res.string.suggestions_blocked_price),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        )
    }
    Failure(CommandCodeOption.Model, Res.string.settings_commandcode_suggestions_error)
    if (picking) SuggestionModelDialog(model.id, settings.models, onDismiss = { picking = false }) {
        picking = false
        onChooseModel(it)
    }
}

/** «$0.03 / $0.13», ou «grátis». */
@Composable
private fun priceText(model: SuggestionModel) =
    if (model.free) stringResource(Res.string.price_free) else "${usd(model.input)} / ${usd(model.output)}"

@Composable
private fun SuggestionModelDialog(
    current: String, models: List<SuggestionModel>, onDismiss: () -> Unit, onChoose: (SuggestionModel) -> Unit,
) {
    var filter by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.suggestions_model)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (models.isEmpty()) {
                    Text(stringResource(Res.string.suggestions_model_empty), style = MaterialTheme.typography.bodyMedium)
                    return@Column
                }
                Text(stringResource(Res.string.suggestions_model_hint), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(Res.string.price_per_million_hint), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    filter, { filter = it }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text(stringResource(Res.string.filter_models)) }, singleLine = true,
                )
                val byId = models.associateBy { it.id }
                // O mesmo recorte e a mesma ordem por preço do seletor de modelo da sessão.
                val keep = current.takeIf { it in byId }
                val shown = modelsByPrice(
                    roleModelGroups(byId.keys.toList(), keep, filter, bare = true).flatMap { it.second },
                    byId.mapValues { ModelPrice(it.value.input, it.value.output) },
                )
                if (shown.isEmpty()) Text(stringResource(Res.string.models_no_results), style = MaterialTheme.typography.bodySmall)
                shown.mapNotNull(byId::get).forEach { model ->
                    val selected = model.id == current
                    Row(
                        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) { onChoose(model) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Column {
                            Text(modelLabel(model.id), style = MaterialTheme.typography.bodyLarge)
                            val detail = MaterialTheme.typography.bodySmall
                            val muted = MaterialTheme.colorScheme.onSurfaceVariant
                            Text(priceText(model), style = detail, color = muted)
                            if (!model.free) Text(stringResource(Res.string.suggestions_model_estimate, usd(model.thousandSuggestions)), style = detail, color = muted)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) } },
    )
}

@Composable
private fun Hint(label: StringResource) = Hint(stringResource(label))

@Composable
private fun Hint(label: String) = Text(label, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ServerAccessDetails(access: ServerAccess) {
    val state = messagingState(access)
    val messaging = when (state) {
        "allowed" -> true
        "unknown" -> null
        else -> false
    }
    AccessRow(Res.string.access_reading, access.reading)
    AccessRow(Res.string.access_messaging, messaging)
    if (state == "guard") Hint(Res.string.message_guard_required)
    AccessRow(Res.string.access_permissions, access.permissions)
    AccessRow(Res.string.files_title, access.files)
    if (access.reading == false || messaging == false || access.permissions == false || access.files == false) {
        Hint(Res.string.access_allow_hint)
    }
    if (access.files == false && access.reading == true) Hint(Res.string.access_files_hint)
}

@Composable
private fun AccessRow(label: StringResource, allowed: Boolean?) {
    val status = when (allowed) {
        true -> Res.string.access_allowed
        false -> Res.string.access_blocked
        null -> Res.string.access_not_reported
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(status),
            style = MaterialTheme.typography.bodyMedium,
            color = if (allowed == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun RadioRow(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().selectable(selected, onClick = onClick, role = Role.RadioButton).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Switch, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

private fun roleLabel(role: String) = when (role) {
    "default" -> Res.string.role_main
    "smol" -> Res.string.role_smol
    "slow" -> Res.string.role_slow
    "vision" -> Res.string.role_vision
    "plan" -> Res.string.role_plan
    "commit" -> Res.string.role_commit
    "tiny" -> Res.string.role_tiny
    "memory" -> Res.string.role_memory
    "task" -> Res.string.role_task
    "widget" -> Res.string.role_widget
    "image" -> Res.string.role_image
    "web" -> Res.string.role_web
    "speech" -> Res.string.role_speech
    "dictation" -> Res.string.role_dictation
    "judge" -> Res.string.role_judge
    else -> Res.string.role_advisor
}

@Composable
private fun ModelSettingRow(title: String, current: String?, emptyLabel: StringResource, enabled: Boolean, onClick: () -> Unit) {
    val (model, level) = current?.let(::splitRole) ?: (null to null)
    val detail = if (model == null) stringResource(emptyLabel)
        else if (level == null) modelLabel(model) else "${modelLabel(model)} · ${thinkingLabel(level)}"
    Column(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Escolhe um modelo anunciado, atual ou digitado, e depois o raciocínio. */
@Composable
private fun RoleDialog(
    title: String, current: String?, models: List<String>, saveError: StringResource?,
    onDismiss: () -> Unit, savingMessage: StringResource? = null, onClear: (() -> Unit)? = null,
    onSave: (String) -> Unit,
) {
    val (currentModel, currentLevel) = current?.let(::splitRole) ?: (null to null)
    var model by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("") }
    var expandedProvider by remember { mutableStateOf<String?>(null) }
    var typed by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            saveError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            savingMessage?.let { Text(stringResource(it)) }
            if (model == null) {
                Text(stringResource(Res.string.role_pick_model), style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(stringResource(Res.string.filter_models)) }, singleLine = true)
                val groups = remember(models, currentModel, filter) { modelPickerGroups(models, currentModel, filter) }
                if (groups.isEmpty() && filter.isNotBlank()) Text(stringResource(Res.string.models_no_results), style = MaterialTheme.typography.bodySmall)
                groups.forEach { (provider, latest, older) ->
                    Text(providerLabel(provider), Modifier.padding(top = 12.dp, bottom = 2.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    latest.forEach { m -> RadioRow(modelOptionLabel(m), m == currentModel) { model = m } }
                    if (older.isNotEmpty()) {
                        val expanded = expandedProvider == provider
                        TextButton(onClick = { expandedProvider = if (expanded) null else provider }) {
                            Text(if (expanded) stringResource(Res.string.models_less) else "${stringResource(Res.string.models_more)} (${older.size})")
                        }
                        if (expanded) older.forEach { m ->
                            RadioRow(modelOptionLabel(m), m == currentModel, Modifier.padding(start = 16.dp)) { model = m }
                        }
                    }
                }
                if (models.isEmpty()) Text(stringResource(Res.string.role_no_models), style = MaterialTheme.typography.bodySmall)
                // Sem agente aberto não há lista: o modelo também pode ser digitado (o servidor confere o formato).
                // Só `provedor/modelo`: o raciocínio vem no passo seguinte, sem duplicar o `:nível`.
                val valid = ROLE_MODEL.matches(typed.trim()) && splitRole(typed.trim()).second == null
                OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(stringResource(Res.string.role_type_model)) }, singleLine = true, isError = typed.isNotBlank() && !valid,
                    trailingIcon = { TextButton(onClick = { model = typed.trim() }, enabled = valid) { Text(stringResource(Res.string.role_use)) } })
            } else {
                Text(stringResource(Res.string.role_pick_thinking), style = MaterialTheme.typography.titleSmall)
                RadioRow(stringResource(Res.string.role_default), model == currentModel && currentLevel == null) { onSave(joinRole(model!!, null)) }
                THINKING_LEVELS.forEach { level -> RadioRow(thinkingLabel(level), model == currentModel && level == currentLevel) { onSave(joinRole(model!!, level)) } }
            }
        }
    }, confirmButton = {
        if (onClear != null) TextButton(onClick = onClear) { Text(stringResource(Res.string.model_shortcut_clear)) }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) } })
}

/** Uma conta do servidor: nome, plano e situação; abaixo, cada provedor (omp) ou as janelas fixas, com barra e renovação. */
@Composable
private fun QuotaCard(account: AccountQuota) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(listOfNotNull(account.name, account.plan).joinToString(" · "), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                when (account.status) {
                    "stale" -> Text(stringResource(Res.string.quota_stale), style = MaterialTheme.typography.labelSmall, color = warningColor())
                    "disabled" -> Text(stringResource(Res.string.quota_disabled), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (account.noQuota) Text(stringResource(Res.string.quota_no_quota), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            account.groups.forEach { group ->
                group.provider?.let { provider ->
                    Text(listOfNotNull(providerLabel(provider), group.plan).joinToString(" · "), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                group.limits.forEach { LimitRow(it) }
                group.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            account.fetchedAt?.let { Text(stringResource(Res.string.quota_fetched, entryTime(it)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun LimitRow(limit: UsageLimit) {
    val label = when (limit.label) {
        WINDOW_FIVE_HOUR -> stringResource(Res.string.quota_five_hour)
        WINDOW_SEVEN_DAY -> stringResource(Res.string.quota_seven_day)
        WINDOW_SEVEN_DAY_OPUS -> stringResource(Res.string.quota_seven_day_opus)
        WINDOW_SEVEN_DAY_SONNET -> stringResource(Res.string.quota_seven_day_sonnet)
        else -> limit.label
    }
    val used = limit.utilization
    val fraction = ((used ?: 0.0) / 100).toFloat().coerceIn(0f, 1f)
    val color = when { limit.exhausted || (used ?: 0.0) >= 90 -> MaterialTheme.colorScheme.error; (used ?: 0.0) >= 70 -> warningColor(); else -> MaterialTheme.colorScheme.primary }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(if (used == null) "—" else "${if (used >= 0) kotlin.math.floor(used + 0.5).toLong() else kotlin.math.ceil(used - 0.5).toLong()}%", style = MaterialTheme.typography.bodyMedium, color = if (limit.exhausted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        if (used != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), color = color, drawStopIndicator = {})
        limit.resetsAt?.let { Text(stringResource(Res.string.quota_resets, entryTime(it)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
