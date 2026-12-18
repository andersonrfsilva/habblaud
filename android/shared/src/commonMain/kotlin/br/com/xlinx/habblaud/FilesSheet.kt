package br.com.xlinx.habblaud

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.stringResource

private fun fileKey(path: String) = "file:$path"

private val liveStatus = Modifier.semantics { liveRegion = LiveRegionMode.Polite }

val LocalArtifactPreview = staticCompositionLocalOf<(@Composable (HabblaudApi, String, String, () -> Unit) -> Unit)?> { null }

internal data class Artifact(val key: String, val name: String, val session: SessionKey? = null)

@Composable
internal fun ArtifactDialog(api: HabblaudApi, center: DownloadCenter, artifact: Artifact, onUnauthorized: () -> Unit, onClose: () -> Unit) {
    val preview = LocalArtifactPreview.current ?: return
    val (key, name) = artifact
    // No desktop, o host trata Esc ao soltar a tecla. No Android, o próprio diálogo recebe Voltar.
    val desktop = LocalDesktopWindow.current != null
    if (desktop) PlatformBackHandler(onBack = onClose)
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !desktop)) {
        Surface(Modifier.fillMaxSize().padding(16.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                DownloadActionGate(center) { run, denied ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { run(artifact, false) }, enabled = center.running(key) == null) {
                            Text(stringResource(if (center.lastSaved(key) == null) Res.string.files_download else Res.string.files_download_again))
                        }
                        TextButton(onClick = onClose) { Text(stringResource(Res.string.files_close)) }
                    }
                    if (denied) Text(stringResource(Res.string.files_permission_denied), liveStatus, color = MaterialTheme.colorScheme.error)
                    HorizontalDivider()
                    Box(Modifier.fillMaxWidth().weight(1f).padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        preview(api, key, name, onUnauthorized)
                    }
                    center.items.firstOrNull { it.key == key && !it.cancelled }?.let { item ->
                        HorizontalDivider()
                        DownloadRow(item, run)
                    }
                }
            }
        }
    }
}

/** Árvore geral de arquivos do servidor, sem relação com a conversa aberta. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilesSheet(api: HabblaudApi, center: DownloadCenter, onUnauthorized: () -> Unit, onClose: () -> Unit) {
    val canPreview = LocalArtifactPreview.current != null
    var preview by remember(api) { mutableStateOf<Artifact?>(null) }
    var roots by remember { mutableStateOf<List<FileRoot>>(emptyList()) }
    var rootsLoading by remember { mutableStateOf(true) }
    var rootsError by remember { mutableStateOf<Exception?>(null) }
    var listing by remember { mutableStateOf<FileListing?>(null) }
    var listingFor by remember { mutableStateOf<String?>(null) }
    var listLoading by remember { mutableStateOf(false) }
    var listError by remember { mutableStateOf<Exception?>(null) }
    var path by remember { mutableStateOf<String?>(null) }
    var rootMenu by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    // Cada requisição tem seu estado; só a mais recente encerra o indicador de carga.
    val tickets = remember { IntArray(2) }
    LaunchedEffect(api, retry) {
        val ticket = ++tickets[0]
        rootsLoading = true; rootsError = null
        try {
            roots = api.filesRoots()
            if (path == null) path = initialFileRoot(roots, null, null)?.path
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            if (e is ApiException && e.status == 401) onUnauthorized()
            rootsError = e
        } finally { if (ticket == tickets[0]) rootsLoading = false }
    }
    LaunchedEffect(path, retry) {
        val target = path ?: return@LaunchedEffect
        val ticket = ++tickets[1]
        // Atualizar a mesma pasta mantém a lista visível; trocar de pasta não mostra a anterior.
        if (listingFor != target) { listing = null; listingFor = target }
        listLoading = true; listError = null
        try { listing = api.filesList(target) }
        catch (e: CancellationException) { throw e } catch (e: Exception) {
            if (e is ApiException && e.status == 401) onUnauthorized()
            listError = e
        } finally { if (ticket == tickets[1]) listLoading = false }
    }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        DownloadActionGate(center) { run, denied ->
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().padding(horizontal = 16.dp).testTag("files-sheet"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.files_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { retry++ }, enabled = !listLoading && !rootsLoading, modifier = Modifier.testTag("files-refresh")) { Text(stringResource(Res.string.deliveries_refresh)) }
                    TextButton(onClick = onClose) { Text(stringResource(Res.string.files_close)) }
                }
                Box {
                    TextButton(onClick = { rootMenu = true }, enabled = roots.isNotEmpty()) {
                        Text(roots.firstOrNull { it.path == listing?.root || it.path == path }?.label ?: stringResource(Res.string.files_root))
                    }
                    DropdownMenu(expanded = rootMenu, onDismissRequest = { rootMenu = false }, modifier = Modifier.heightIn(max = MENU_MAX_HEIGHT)) {
                        roots.forEach { root -> DropdownMenuItem(text = { Column { Text(root.label); Text(root.path, style = MaterialTheme.typography.bodySmall) } }, onClick = { path = root.path; rootMenu = false }) }
                    }
                }
                listing?.let { current ->
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { path = current.root }) { Text(roots.firstOrNull { it.path == current.root }?.label ?: current.root) }
                        fileBreadcrumbs(current.root, current.path).forEach { (name, target) ->
                            Text("/")
                            TextButton(onClick = { path = target }) { Text(name) }
                        }
                    }
                    if (current.path != current.root) TextButton(onClick = { path = current.path.substringBeforeLast('/').ifEmpty { "/" } }, modifier = Modifier.testTag("files-parent")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                        Text(stringResource(Res.string.files_parent))
                    }
                }
                if (denied) Text(stringResource(Res.string.files_permission_denied), liveStatus.testTag("files-permission-denied"), color = MaterialTheme.colorScheme.error)
                val current = listing
                val failure = if (path == null) rootsError else if (current == null) listError else null
                if (current != null && listLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (current != null && listError != null) Row(liveStatus.testTag("files-stale"), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.files_stale), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { retry++ }) { Text(stringResource(Res.string.files_retry)) }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        failure != null -> Column(Modifier.align(Alignment.Center).then(liveStatus)) {
                            val forbidden = failure is ApiException && failure.status == 403
                            Text(if (forbidden) stringResource(Res.string.files_disabled) else stringResource(Res.string.files_error, (failure as? ApiException)?.detail ?: failure.message.orEmpty()), Modifier.testTag("files-error"), color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { retry++ }) { Text(stringResource(Res.string.files_retry)) }
                        }
                        path == null && !rootsLoading -> Text(stringResource(Res.string.files_no_roots), Modifier.align(Alignment.Center).then(liveStatus))
                        current == null -> Column(Modifier.align(Alignment.Center).then(liveStatus), horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(); Text(stringResource(Res.string.files_loading)) }
                        current.entries.isEmpty() -> Text(stringResource(Res.string.files_empty), Modifier.align(Alignment.Center))
                        else -> LazyColumn(Modifier.fillMaxSize()) {
                            items(current.entries.sortedWith(compareBy<FileEntry> { it.type != "dir" }.thenBy { it.name.lowercase() }), key = { it.name }) { entry ->
                                val directory = entry.type == "dir"
                                val full = current.path.trimEnd('/') + "/" + entry.name
                                val action = when {
                                    directory -> Modifier.clickable { path = full }
                                    canPreview -> Modifier.clickable(onClickLabel = stringResource(Res.string.files_preview)) { preview = Artifact(fileKey(full), entry.name) }
                                    else -> Modifier
                                }
                                Row(Modifier.fillMaxWidth().testTag("files-entry:${entry.name}").then(action).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (directory) Icon(Icons.Default.Folder, stringResource(Res.string.files_root))
                                    Column(Modifier.weight(1f)) {
                                        Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(listOfNotNull(if (directory) null else fileSize(entry.size), entryTime(entry.mtime)).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (!directory && canPreview) TextButton(onClick = { preview = Artifact(fileKey(full), entry.name) }) {
                                        Text(stringResource(Res.string.files_preview))
                                    }
                                    if (!directory) FileActions(center, Artifact(fileKey(full), entry.name), "files-download:${entry.name}", run)
                                }
                            }
                            if (current.truncated) item { Text(stringResource(Res.string.files_truncated, current.entries.size)) }
                        }
                    }
                }
                FileDownloads(center, run)
            }
            preview?.let { ArtifactDialog(api, center, it, onUnauthorized) { preview = null } }
        }
    }
}

/** Os clientes sem visualizador mantêm o download direto pela fila do servidor. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LinkDownloadSheet(api: HabblaudApi, center: DownloadCenter, path: String, onUnauthorized: () -> Unit, onClose: () -> Unit) {
    if (LocalArtifactPreview.current != null) {
        ArtifactDialog(api, center, Artifact(fileKey(path), path.substringAfterLast('/')), onUnauthorized, onClose)
        return
    }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        DownloadActionGate(center) { run, denied ->
            val name = path.substringAfterLast('/')
            LaunchedEffect(path) {
                run(Artifact(fileKey(path), name), false)
            }
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp).testTag("link-download-sheet"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.files_downloads), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text(stringResource(Res.string.files_close)) }
                }
                if (denied) Text(stringResource(Res.string.files_permission_denied), liveStatus, color = MaterialTheme.colorScheme.error)
                FileDownloads(center, run, maxHeight = 320.dp)
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

/** Ações de uma linha: baixar; com download em andamento, desligada; depois de salvo, abrir e baixar novamente. */
@Composable
internal fun FileActions(center: DownloadCenter, artifact: Artifact, tag: String, run: (Artifact, Boolean) -> Unit) {
    val (key, name) = artifact
    val active = center.running(key)
    val saved = center.lastSaved(key)
    when {
        active != null -> TextButton(onClick = {}, enabled = false, modifier = Modifier.testTag(tag)) { Text(stringResource(Res.string.files_downloading)) }
        saved?.saved != null -> Column(horizontalAlignment = Alignment.End) {
            OpenButton(saved, name, Modifier.testTag("files-open:$name"))
            val again = stringResource(Res.string.files_download_again_named, name)
            TextButton(onClick = { run(artifact, false) }, modifier = Modifier.testTag(tag).semantics { contentDescription = again }) { Text(stringResource(Res.string.files_download_again)) }
        }
        else -> {
            val label = stringResource(Res.string.files_download_named, name)
            TextButton(onClick = { run(artifact, false) }, modifier = Modifier.testTag(tag).semantics { contentDescription = label }) { Text(stringResource(Res.string.files_download)) }
        }
    }
}

@Composable
private fun OpenButton(item: FileDownload, name: String, modifier: Modifier = Modifier) {
    val saved = item.saved ?: return
    val label = stringResource(if (openDownloadIsShare) Res.string.files_share_named else Res.string.files_open_named, name)
    TextButton(onClick = { try { openDownload(saved); item.error = null } catch (e: Exception) { item.error = e.message.orEmpty() } }, modifier = modifier.semantics { contentDescription = label }) {
        Text(stringResource(if (openDownloadIsShare) Res.string.files_share else Res.string.files_open))
    }
}

/** Downloads deste servidor, o mais novo em cima: uma linha por arquivo com estado, progresso e ações. */
@Composable
internal fun FileDownloads(center: DownloadCenter, run: (Artifact, Boolean) -> Unit, maxHeight: androidx.compose.ui.unit.Dp = 216.dp) {
    val downloads = center.items
    if (downloads.isEmpty()) return
    HorizontalDivider()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("${stringResource(Res.string.files_downloads)} (${downloads.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (downloads.any { !it.running }) TextButton(onClick = center::clearFinished, modifier = Modifier.testTag("files-downloads-clear")) {
            Text(stringResource(Res.string.files_downloads_clear))
        }
    }
    LazyColumn(Modifier.heightIn(max = maxHeight)) {
        items(downloads) { item -> DownloadRow(item, run) }
    }
}

@Composable
private fun DownloadRow(item: FileDownload, run: (Artifact, Boolean) -> Unit) {
    val saved = item.saved
    val error = item.error
    val total = item.total
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when {
                error != null -> Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
                saved != null -> Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                item.cancelled -> Icon(Icons.Default.Close, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                total != null && total > 0 -> CircularProgressIndicator(progress = { (item.received.toFloat() / total).coerceIn(0f, 1f) }, Modifier.size(20.dp), strokeWidth = 2.dp)
                else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            val status = when {
                error != null && item.errorStatus == 404 && item.reloaded -> stringResource(Res.string.deliveries_item_updated)
                error != null -> stringResource(Res.string.files_error, error)
                saved != null -> stringResource(Res.string.files_saved_as, saved.name)
                item.cancelled -> stringResource(Res.string.files_cancelled)
                total != null && total > 0 -> "${fileSize(item.received)} / ${fileSize(total)} · ${(item.received * 100 / total).coerceIn(0, 100)}%"
                else -> "${stringResource(Res.string.files_downloading)} ${fileSize(item.received)}"
            }
            Text(
                status,
                (if (saved != null && error == null) Modifier.testTag("files-completed:${item.name}") else Modifier).then(if (item.running) Modifier else liveStatus),
                style = MaterialTheme.typography.bodySmall,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (item.running) {
            val cancel = stringResource(Res.string.files_cancel_named, item.name)
            IconButton(onClick = { item.job?.cancel() }) { Icon(Icons.Default.Close, cancel) }
        }
        if (error != null && saved == null) {
            val label = stringResource(Res.string.files_retry_named, item.name)
            TextButton(onClick = { run(item.artifact, true) }, modifier = Modifier.testTag("files-retry:${item.name}").semantics { contentDescription = label }) { Text(stringResource(Res.string.files_retry)) }
        }
        if (saved != null) OpenButton(item, item.name)
        if (saved != null && canShowDownloadFolder) IconButton(onClick = { try { showDownloadFolder(saved); item.error = null } catch (e: Exception) { item.error = e.message.orEmpty() } }) {
            Icon(Icons.Default.FolderOpen, stringResource(Res.string.files_show_folder))
        }
    }
}

internal fun fileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
    else -> "${bytes / (1024L * 1024 * 1024)} GB"
}
