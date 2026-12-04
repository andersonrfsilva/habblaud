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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.stringResource

internal class FileDownload(val key: String, val name: String) {
    var received by mutableStateOf(0L)
    var total by mutableStateOf<Long?>(null)
    var saved by mutableStateOf<SavedDownload?>(null)
    var error by mutableStateOf<String?>(null)
    var cancelled by mutableStateOf(false)
    var job: Job? = null
    val running get() = saved == null && error == null && !cancelled
}

internal fun CoroutineScope.startFileDownload(
    item: FileDownload,
    onUnauthorized: () -> Unit,
    download: suspend (write: suspend (ByteArray, Int) -> Unit, progress: (Long, Long?) -> Unit) -> Unit,
) {
    item.job = launch {
        var destination: DownloadTarget? = null
        try {
            val target = createDownload(item.name)
            destination = target
            download(target::write) { received, total -> item.received = received; item.total = total }
            currentCoroutineContext().ensureActive()
            item.saved = target.complete()
            destination = null
        } catch (e: CancellationException) { item.cancelled = true; throw e }
        catch (e: Exception) {
            if (e is ApiException && e.status == 401) onUnauthorized()
            item.error = (e as? ApiException)?.detail ?: e.message.orEmpty()
        } finally {
            destination?.let { target ->
                try { withContext(NonCancellable + Dispatchers.Default) { target.abort() } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Preserve the download error or cancellation. */ }
            }
        }
    }
}

/** `download`: arquivo do servidor tocado num link da conversa; a janela abre na pasta dele e já baixa. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilesSheet(api: HabblaudApi, selected: SessionItem?, onUnauthorized: () -> Unit, download: String? = null, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var roots by remember { mutableStateOf<List<FileRoot>>(emptyList()) }
    var listing by remember { mutableStateOf<FileListing?>(null) }
    var path by remember { mutableStateOf(download?.substringBeforeLast('/')?.ifEmpty { "/" }) }
    var pending by remember { mutableStateOf(download) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var forbidden by remember { mutableStateOf(false) }
    var rootMenu by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val downloads = remember { mutableStateListOf<FileDownload>() }
    fun failed(e: Exception) {
        if (e is ApiException && e.status == 401) onUnauthorized()
        forbidden = e is ApiException && e.status == 403
        error = (e as? ApiException)?.detail ?: e.message.orEmpty()
    }
    LaunchedEffect(api, retry) {
        loading = true; error = null; forbidden = false
        try {
            roots = api.filesRoots()
            if (path == null) path = initialFileRoot(roots, selected?.roomId, selected?.project)?.path
        } catch (e: CancellationException) { throw e } catch (e: Exception) { failed(e) }
        finally { loading = false }
    }
    LaunchedEffect(path, retry) {
        val target = path ?: return@LaunchedEffect
        loading = true; error = null; forbidden = false; listing = null
        try { listing = api.filesList(target) }
        catch (e: CancellationException) { throw e } catch (e: Exception) { failed(e) }
        finally { loading = false }
    }
    fun downloadPath(key: String, name: String) {
        val item = FileDownload(key, name)
        downloads.add(0, item)
        scope.startFileDownload(item, onUnauthorized) { write, progress -> api.downloadFile(item.key, write, progress) }
    }
    fun download(entry: FileEntry, parent: String) = downloadPath(parent.trimEnd('/') + "/" + entry.name, entry.name)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        DownloadPermissionGate { allowed, request ->
            LaunchedEffect(allowed, pending) {
                val link = pending
                if (allowed && link != null) {
                    pending = null
                    downloadPath(link, link.substringAfterLast('/'))
                }
            }
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().padding(horizontal = 16.dp).testTag("files-sheet"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.files_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text(stringResource(Res.string.files_close)) }
                }
                Box {
                    TextButton(onClick = { rootMenu = true }, enabled = roots.isNotEmpty()) {
                        Text(roots.firstOrNull { it.path == listing?.root || it.path == path }?.label ?: stringResource(Res.string.files_root))
                    }
                    DropdownMenu(expanded = rootMenu, onDismissRequest = { rootMenu = false }) {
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
                if (!allowed) TextButton(onClick = request) { Text(stringResource(Res.string.files_download)) }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        loading -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(); Text(stringResource(Res.string.files_loading)) }
                        error != null -> Column(Modifier.align(Alignment.Center)) {
                            Text(if (forbidden) stringResource(Res.string.files_disabled) else stringResource(Res.string.files_error, error.orEmpty()), Modifier.testTag("files-error"), color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { retry++ }) { Text(stringResource(Res.string.files_open)) }
                        }
                        roots.isEmpty() -> Text(stringResource(Res.string.files_no_roots), Modifier.align(Alignment.Center))
                        listing?.entries?.isEmpty() == true -> Text(stringResource(Res.string.files_empty), Modifier.align(Alignment.Center))
                        else -> LazyColumn(Modifier.fillMaxSize()) {
                            items(listing?.entries.orEmpty().sortedWith(compareBy<FileEntry> { it.type != "dir" }.thenBy { it.name.lowercase() }), key = { it.name }) { entry ->
                                val directory = entry.type == "dir"
                                Row(Modifier.fillMaxWidth().testTag("files-entry:${entry.name}").then(if (directory) Modifier.clickable { path = listing!!.path.trimEnd('/') + "/" + entry.name } else Modifier).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (directory) Icon(Icons.Default.Folder, stringResource(Res.string.files_root))
                                    Column(Modifier.weight(1f)) {
                                        Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(listOfNotNull(if (directory) null else fileSize(entry.size), entryTime(entry.mtime)).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (!directory) TextButton(onClick = { download(entry, listing!!.path) }, enabled = allowed && downloads.none { it.key == listing!!.path.trimEnd('/') + "/" + entry.name && it.running }, modifier = Modifier.testTag("files-download:${entry.name}")) { Text(stringResource(Res.string.files_download)) }
                                }
                            }
                            if (listing?.truncated == true) item { Text(stringResource(Res.string.files_truncated, listing!!.entries.size)) }
                        }
                    }
                }
                FileDownloads(downloads)
            }
        }
    }
}

/** Downloads desta janela, o mais novo em cima: uma linha por arquivo com estado, progresso e ações. */
@Composable
internal fun FileDownloads(downloads: MutableList<FileDownload>) {
    if (downloads.isEmpty()) return
    HorizontalDivider()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("${stringResource(Res.string.files_downloads)} (${downloads.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (downloads.any { !it.running }) TextButton(onClick = { downloads.removeAll { !it.running } }, modifier = Modifier.testTag("files-downloads-clear")) {
            Text(stringResource(Res.string.files_downloads_clear))
        }
    }
    LazyColumn(Modifier.heightIn(max = 216.dp)) {
        items(downloads) { item -> DownloadRow(item) }
    }
}

@Composable
private fun DownloadRow(item: FileDownload) {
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
                error != null -> stringResource(Res.string.files_error, error)
                saved != null -> stringResource(Res.string.files_completed)
                item.cancelled -> stringResource(Res.string.files_cancelled)
                total != null && total > 0 -> "${fileSize(item.received)} / ${fileSize(total)} · ${(item.received * 100 / total).coerceIn(0, 100)}%"
                else -> "${stringResource(Res.string.files_downloading)} ${fileSize(item.received)}"
            }
            Text(
                status,
                if (saved != null && error == null) Modifier.testTag("files-completed:${item.name}") else Modifier,
                style = MaterialTheme.typography.bodySmall,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (item.running) IconButton(onClick = { item.job?.cancel() }) { Icon(Icons.Default.Close, stringResource(Res.string.cancel)) }
        if (saved != null) {
            TextButton(onClick = { try { openDownload(saved); item.error = null } catch (e: Exception) { item.error = e.message.orEmpty() } }) { Text(stringResource(Res.string.files_open)) }
            if (canShowDownloadFolder) IconButton(onClick = { try { showDownloadFolder(saved); item.error = null } catch (e: Exception) { item.error = e.message.orEmpty() } }) {
                Icon(Icons.Default.FolderOpen, stringResource(Res.string.files_show_folder))
            }
        }
    }
}

internal fun fileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
    else -> "${bytes / (1024L * 1024 * 1024)} GB"
}
