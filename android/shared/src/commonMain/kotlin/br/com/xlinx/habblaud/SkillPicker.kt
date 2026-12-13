package br.com.xlinx.habblaud

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun rememberSkillCatalog(
    api: HabblaudApi,
    item: SessionItem,
    agent: String,
    store: LocalStateStore,
    onUnauthorized: () -> Unit,
): Pair<List<Skill>, SkillHistory>? {
    var attempt by remember { mutableIntStateOf(0) }
    var catalog by remember { mutableStateOf<List<Skill>?>(null) }
    var history by remember { mutableStateOf(SkillHistory()) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        try {
            val skills = api.skills(agent, item.key)
            val saved = store.skillHistory(SkillAccount(item.key))
            ensureActive()
            history = saved
            catalog = skills
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            failed = true
            if (e is ApiException && e.status == 401) onUnauthorized()
        }
    }
    if (failed) Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(Res.string.skills_error), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = { failed = false; attempt++ }) { Text(stringResource(Res.string.skills_retry)) }
    } else if (catalog == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    return catalog?.let { it to history }
}

@Composable
internal fun SkillPicker(
    catalog: List<Skill>,
    saved: SkillHistory,
    token: SkillCommand,
    modifier: Modifier,
    canInsert: (Skill) -> Boolean,
    onDismiss: () -> Unit,
    onChoose: (Skill) -> Unit,
    onFavorite: (String, Boolean) -> Unit,
): (Key) -> Boolean {
    var history by remember(saved) { mutableStateOf(saved) }
    val query = token.query
    val rows = remember(catalog, history, token) { catalog.suggestions(query, history, token.start == 0) }
    return PickerRows(rows, query, modifier, history, canInsert, onDismiss, onChoose) { name, favorite ->
        history = history.favorite(name, favorite)
        onFavorite(name, favorite)
    }
}

@Composable
internal fun CompletionPicker(
    api: HabblaudApi, session: SessionKey, agent: String, slash: String, modifier: Modifier,
    onDismiss: () -> Unit, onChoose: (String) -> Unit,
): ((Key) -> Boolean)? {
    var result by remember(api, session, agent, slash) { mutableStateOf<SlashCompletions?>(null) }
    LaunchedEffect(api, session, agent, slash) {
        kotlinx.coroutines.delay(180)
        try {
            val response = api.completions(agent, session, slash)
            ensureActive()
            result = response
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Older servers may not support completions. Manual editing remains available.
        }
    }
    val suggestions = result ?: return null
    suggestions.hint?.let {
        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    if (suggestions.items.isEmpty()) return null
    return PickerRows(suggestions.items, slash, modifier, null, { true }, onDismiss,
        { onChoose(requireNotNull(it.completionText)) })
}

@Composable
private fun PickerRows(
    rows: List<Skill>, query: String, modifier: Modifier, history: SkillHistory?,
    canInsert: (Skill) -> Boolean, onDismiss: () -> Unit, onChoose: (Skill) -> Unit,
    onFavorite: ((String, Boolean) -> Unit)? = null,
): (Key) -> Boolean {
    var index by remember(rows, query) { mutableIntStateOf(rows.indexOfFirst(canInsert).coerceAtLeast(0)) }
    PlatformBackHandler(enabled = true, onBack = onDismiss)
    // Android may dispatch Back only to the IME while it is visible.
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(ime, density) {
        var shown = false
        snapshotFlow { ime.getBottom(density) > 0 }.collect { visible ->
            if (shown && !visible) onDismiss()
            shown = visible
        }
    }
    val list = rememberLazyListState()
    LaunchedEffect(rows, query, index) {
        if (rows.isNotEmpty() && list.layoutInfo.visibleItemsInfo.none {
                it.index == index && it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset
            }) list.scrollToItem(index)
    }
    val label = stringResource(if (history == null) Res.string.command_arguments_title else Res.string.skills_title)
    Surface(modifier.fillMaxWidth().heightIn(max = 196.dp).testTag("skill-suggestions").semantics {
        contentDescription = label
        liveRegion = LiveRegionMode.Polite
    }, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        when {
            rows.isEmpty() -> Text(stringResource(Res.string.skills_empty), Modifier.padding(12.dp))
            else -> LazyColumn(state = list) {
                itemsIndexed(rows, key = { _, skill -> skill.tag }) { position, skill ->
                    val favorite = history?.favorites?.contains(skill.name) == true
                    Surface(color = if (position == index) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainer) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { onChoose(skill) }, enabled = canInsert(skill),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.weight(1f).testTag(skill.tag).semantics { selected = position == index },
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(if (skill.completionText != null) skill.name else
                                        stringResource(if (skill.command) Res.string.command_row else Res.string.skill_row, skill.name),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    skill.description?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall, maxLines = if (history == null) 3 else 1,
                                            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            if (!skill.command && onFavorite != null) IconButton(onClick = {
                                onFavorite(skill.name, !favorite)
                            }, modifier = Modifier.testTag("skill-star:${skill.name}")) {
                                val action = stringResource(if (favorite) Res.string.skills_unfavorite else Res.string.skills_favorite)
                                Icon(if (favorite) Icons.Filled.Star else Icons.Outlined.StarBorder, "$action ${skill.name}")
                            }
                        }
                    }
                }
            }
        }
    }
    return { key ->
        when (key) {
            Key.Escape, Key.Back -> { onDismiss(); true }
            Key.DirectionDown -> { if (index < rows.lastIndex) index++; true }
            Key.DirectionUp -> { if (index > 0) index--; true }
            Key.Enter, Key.NumPadEnter -> {
                rows.getOrNull(index)?.takeIf(canInsert)?.let(onChoose)
                true
            }
            else -> false
        }
    }
}

@Composable
internal fun SkillChips(names: List<String>, onRemove: (String) -> Unit) {
    val list = rememberLazyListState()
    LaunchedEffect(names.size) { list.scrollToItem(names.lastIndex) }
    LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(names, key = { _, name -> name }) { _, name ->
            InputChip(selected = true, onClick = { onRemove(name) },
                label = { Text("/$name ×") }, modifier = Modifier.testTag("skill-chip:$name"))
        }
    }
}
