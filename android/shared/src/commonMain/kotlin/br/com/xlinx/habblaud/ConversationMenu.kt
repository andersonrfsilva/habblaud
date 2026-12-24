package br.com.xlinx.habblaud

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.ComposerState
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.ModelCatalog
import br.com.xlinx.habblaud.data.ModelPrice
import br.com.xlinx.habblaud.data.ReadingController
import br.com.xlinx.habblaud.data.ReadingState
import br.com.xlinx.habblaud.data.SessionItem
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.controlKinds
import br.com.xlinx.habblaud.data.controlPending
import br.com.xlinx.habblaud.data.messageDelivery
import br.com.xlinx.habblaud.data.modelLabel
import br.com.xlinx.habblaud.data.modelOptionLabel
import br.com.xlinx.habblaud.data.sessionModelGroups
import br.com.xlinx.habblaud.data.modelPickerLabel
import br.com.xlinx.habblaud.data.modelPriceSuffix
import br.com.xlinx.habblaud.data.modelsByPrice
import br.com.xlinx.habblaud.data.providerLabel
import br.com.xlinx.habblaud.data.supportsNewSession
import br.com.xlinx.habblaud.data.supportsSessionControl
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal fun menuCurrentModel(model: String?, models: List<String>): String? = model?.let {
    if ('/' in it) it else models.firstOrNull { option -> option.substringAfter('/') == it }
}

/**
 * Menu em páginas da conversa aberta: a principal lista os grupos; tocar num grupo troca o conteúdo pela lista dele,
 * com "‹ Voltar". Mantém a estrutura do menu estável, mas atualiza os valores quando as preferências chegam.
 */
@Composable
internal fun ConversationMenuContent(
    scroll: ScrollState,
    close: () -> Unit,
    dismissItem: @Composable () -> Unit,
    liveSession: SessionItem?,
    state: ReadingState,
    composer: ComposerState,
    controller: ReadingController,
    store: LocalStateStore,
    scope: CoroutineScope,
    callKey: SessionKey?,
    view: String,
    onViewChange: (SessionKey, String) -> Unit,
    deliverMode: String,
    onDeliverModeChange: (SessionKey, String) -> Unit,
    loaded: Boolean,
    catalog: ModelCatalog?,
    catalogError: Boolean,
    onCatalogMenuChange: (Boolean) -> Unit,
    onCatalogRetry: () -> Unit,
    availableModels: List<String>,
    availablePrices: Map<String, ModelPrice>,
    availableIntelligence: Map<String, Int>,
    modelOrderByPrice: Boolean,
    onFindOpen: () -> Unit,
    onDeliveriesOpen: () -> Unit,
    onConfirmNew: () -> Unit,
    asideDockedAvailable: Boolean,
    onAsideOpen: (String) -> Unit,
) {
    val selected = remember(liveSession?.key) { liveSession }
    DisposableEffect(selected?.key) { onDispose { onCatalogMenuChange(false) } }
    var page by remember(selected?.key) { mutableStateOf("") }
    LaunchedEffect(page) { scroll.scrollTo(0) }
    var modelQuery by remember(selected?.key) { mutableStateOf("") }
    val agentId = selected?.agentId
    val omp = selected?.key?.provider == "omp" && agentId != null && !selected.sub
    val sessionControls = supportsSessionControl(selected?.key?.provider) && agentId != null && selected?.sub == false
    val controls = if (agentId != null && selected?.sub == false) controlKinds(selected.key.provider) else emptySet()
    val canControl = callKey != selected?.key && liveSession?.agentId == agentId && sessionControlsAvailable(liveSession, state)
    val canChangeModel = canControl && !composer.controlPending
    @Composable fun Back() = DropdownMenuItem(
        text = { Text(stringResource(Res.string.back), style = MaterialTheme.typography.labelLarge) },
        leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(20.dp)) },
        onClick = { modelQuery = ""; page = ""; onCatalogMenuChange(false) },
    )
    @Composable fun Group(label: StringResource, value: String?, target: String, enabled: Boolean = true, modifier: Modifier = Modifier) = DropdownMenuItem(
        text = { Column { Text(stringResource(label)); value?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) } } },
        modifier = modifier,
        trailingIcon = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
        enabled = enabled,
        onClick = { page = target; if (target == "model") { onCatalogMenuChange(true); if (catalogError) onCatalogRetry() } },
    )
    @Composable fun Choice(label: String, checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
        DropdownMenuItem(
            text = { Text(label) },
            modifier = modifier,
            leadingIcon = { RadioButton(selected = checked, onClick = null, enabled = enabled) },
            enabled = enabled,
            onClick = onClick,
        )
    val viewLabels = listOf("all" to Res.string.view_all, "prompts" to Res.string.view_prompts, "no_tools" to Res.string.view_no_tools)
    val deliverLabels = listOf("aside" to Res.string.deliver_aside, "followUp" to Res.string.deliver_follow_up, "steer" to Res.string.deliver_steer)
        .filter { it.first in deliveryModes(selected?.key?.provider) }
    // O modelo da sessão pode vir sem o provedor: o da lista que bate com ele, com o provedor.
    val commandCode = selected?.key?.provider == "commandcode"
    val currentModel = selected?.let { menuCurrentModel(it.model, availableModels) }
    when (page) {
        "view" -> {
            Back()
            viewLabels.forEach { (value, label) ->
                Choice(stringResource(label), view == value) {
                    selected?.key?.let { key -> onViewChange(key, value); scope.launch { store.setSessionView(key, value) } }
                    close()
                }
            }
        }
        "deliver" -> {
            Back()
            deliverLabels.forEach { (mode, label) ->
                Choice(stringResource(label), messageDelivery(selected?.key?.provider, deliverMode) == mode) {
                    selected?.key?.let { key -> onDeliverModeChange(key, mode); scope.launch { store.setSessionDeliverAs(key, mode) } }
                    close()
                }
            }
        }
        "model" -> {
            Back()
            if (catalogError) DropdownMenuItem(text = { Text(stringResource(Res.string.network_error)) }, onClick = onCatalogRetry)
            OutlinedTextField(
                modelQuery, { modelQuery = it },
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                label = { Text(stringResource(Res.string.filter_models)) },
                singleLine = true,
            )
            // Como no seletor dos papéis: por provedor/fabricante, a versão mais nova primeiro, sem variantes ocultas nem cópias datadas.
            var expandedProvider by remember { mutableStateOf<String?>(null) }
            val groups = remember(availableModels, currentModel, modelQuery, commandCode) { sessionModelGroups(availableModels, currentModel, modelQuery, commandCode) }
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
        "thinking" -> {
            Back()
            thinkingLevels(selected?.key?.provider).forEach { level ->
                Choice(thinkingLabel(level), level == selected!!.thinking, enabled = canChangeModel) {
                    controller.messages.setThinking(agentId!!, level)
                    close()
                }
            }
        }
        else -> {
            if (selected != null) DropdownMenuItem(
                text = { Text(stringResource(Res.string.find_in_conversation)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                onClick = { close(); onFindOpen() },
            )
            // «Arquivos» da conversa (principal ou subagente): só as entregas dessa sessão, direto.
            DropdownMenuItem(
                modifier = Modifier.testTag("files-menu"),
                enabled = selected != null,
                text = { Text(stringResource(Res.string.files_title)) },
                onClick = { onDeliveriesOpen(); close() },
            )
            Group(Res.string.view_menu, viewLabels.firstOrNull { it.first == view }?.let { stringResource(it.second) }, "view", loaded)
            if (sessionControls) {
                Group(Res.string.deliver_mode, deliverLabels.firstOrNull { it.first == messageDelivery(selected?.key?.provider, deliverMode) }?.let { stringResource(it.second) }, "deliver", loaded)
                // O Command Code troca de conversa pelo elenco: só quem o Habblaud abriu, e ocioso.
                if (supportsNewSession(selected?.key?.provider) || (commandCode && selected?.castOpened == true && selected.cast != null)) DropdownMenuItem(
                    modifier = Modifier.testTag("session-new"),
                    text = { Text(stringResource(Res.string.session_new)) },
                    enabled = canControl && !composer.loading && !composer.sending && !composer.controlPending && (!commandCode || liveSession?.status == "idle"),
                    onClick = { onConfirmNew(); close() },
                )
            }
            if ("model" in controls) {
                val hasModels = liveSession?.modelCatalog != null || availableModels.isNotEmpty()
                Group(Res.string.model_menu, (currentModel ?: selected!!.model)?.let { if (commandCode) modelOptionLabel(it) else modelLabel(it) }, "model", canChangeModel && hasModels)
                Group(Res.string.thinking_menu, selected?.thinking?.let { thinkingLabel(it) }, "thinking", canChangeModel)
            }
            if ("compact" in controls) DropdownMenuItem(
                modifier = Modifier.testTag("session-compact"),
                text = { Text(stringResource(Res.string.compact)) },
                enabled = canChangeModel && liveSession?.status == "idle",
                onClick = { controller.messages.compact(agentId!!); close() },
            )
            if (omp) {
                DropdownMenuItem(
                    modifier = Modifier.testTag("session-document-close"),
                    text = { Text(stringResource(Res.string.session_document_close)) },
                    enabled = canControl && composer.key == selected?.key && !composer.loading && !composer.sending,
                    onClick = { controller.messages.documentAndClose(agentId!!); close() },
                )
                DropdownMenuItem(text = { Text(stringResource(Res.string.shake)) }, enabled = canChangeModel, onClick = { controller.messages.shake(agentId!!); close() })
                DropdownMenuItem(
                    modifier = Modifier.testTag("aside-menu"),
                    text = { Text(stringResource(Res.string.aside_menu)) },
                    enabled = canControl,
                    onClick = {
                        if (!asideDockedAvailable) controller.asides.open(agentId!!)
                        onAsideOpen(agentId!!)
                        close()
                    },
                )
            }
            dismissItem()
        }
    }
}
