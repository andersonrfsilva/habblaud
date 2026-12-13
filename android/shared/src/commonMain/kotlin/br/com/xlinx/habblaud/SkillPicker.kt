package br.com.xlinx.habblaud

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SkillPicker(
    api: HabblaudApi,
    item: SessionItem,
    agent: String,
    store: LocalStateStore,
    canInsert: (String) -> Boolean,
    onUnauthorized: () -> Unit,
    onDismiss: () -> Unit,
    onChoose: (String) -> Unit,
    onFavorite: (String, Boolean) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var catalog by remember { mutableStateOf<List<Skill>?>(null) }
    var history by remember { mutableStateOf(SkillHistory()) }
    var failed by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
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
    val filtered = remember(catalog, query) {
        val needle = query.trim()
        catalog.orEmpty().filter { it.matches(needle) }
    }
    val byName = remember(filtered) { filtered.associateBy { it.name } }
    val visibleHistory = remember(history, byName) { history.forCatalog(byName.keys) }
    val favorites = visibleHistory.favorites.mapNotNull { byName[it] }
    val recent = visibleHistory.recent.mapNotNull { byName[it] }
    fun chooseFirst() {
        val first = favorites.firstOrNull { canInsert(it.name) }
            ?: recent.firstOrNull { canInsert(it.name) }
            ?: filtered.firstOrNull { canInsert(it.name) }
        first?.let { onChoose(it.name) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.skills_title)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) } },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent {
                        if (it.key != Key.Enter && it.key != Key.NumPadEnter) false else {
                            if (it.type == KeyEventType.KeyUp) chooseFirst()
                            true
                        }
                    },
                    label = { Text(stringResource(Res.string.skills_search)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { chooseFirst() }),
                )
                LaunchedEffect(Unit) { focus.requestFocus() }
                when {
                    failed -> Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                        Text(stringResource(Res.string.skills_error), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { failed = false; attempt++ }) { Text(stringResource(Res.string.skills_retry)) }
                    }
                    catalog == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    filtered.isEmpty() -> Text(stringResource(Res.string.skills_empty), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    else -> LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        val sections = listOf(
                            Res.string.skills_favorites to favorites,
                            Res.string.skills_recent to recent,
                            null to filtered.filterNot { it.name in visibleHistory.favorites || it.name in visibleHistory.recent },
                        )
                        sections.forEachIndexed { index, (title, skills) ->
                            if (title != null && skills.isNotEmpty()) item {
                                Text(stringResource(title), style = MaterialTheme.typography.labelMedium)
                            }
                            items(skills, key = { "$index:${it.name}" }) { skill ->
                                val favorite = skill.name in history.favorites
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = { onChoose(skill.name) }, enabled = canInsert(skill.name), modifier = Modifier.weight(1f)) {
                                        Column(Modifier.fillMaxWidth()) {
                                            Text(skill.name)
                                            skill.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                        }
                                    }
                                    IconButton(onClick = {
                                        history = history.favorite(skill.name, !favorite)
                                        onFavorite(skill.name, !favorite)
                                    }) {
                                        Icon(if (favorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                            stringResource(if (favorite) Res.string.skills_unfavorite else Res.string.skills_favorite))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}
