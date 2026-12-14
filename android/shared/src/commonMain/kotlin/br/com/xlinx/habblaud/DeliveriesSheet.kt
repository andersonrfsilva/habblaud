package br.com.xlinx.habblaud

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Só os arquivos entregues na sessão `selected` (conversa principal ou subagente), do mais recente para o mais antigo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeliveriesSheet(api: HabblaudApi, selected: SessionItem, center: DownloadCenter, onUnauthorized: () -> Unit, onClose: () -> Unit) {
    var files by remember { mutableStateOf<List<Pair<Delivery, DeliveryAttachment>>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<StringResource?>(null) }
    val ticket = remember { IntArray(1) }
    val sessionKey = deliverySessionKey(selected)
    val canPreview = LocalArtifactPreview.current != null
    var preview by remember(api, sessionKey) { mutableStateOf<Artifact?>(null) }
    LaunchedEffect(api, sessionKey, refresh) {
        val mine = ++ticket[0]
        loading = true
        error = null
        try {
            // Os dados anteriores continuam visíveis durante a atualização e depois de uma falha.
            files = deliveriesOf(api.deliveries(sessionKey), sessionKey).flatMap { delivery -> delivery.attachments.map { delivery to it } }
            loaded = true
            center.items.forEach { if (it.reloadRequested) it.reloaded = true }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val status = (e as? ApiException)?.status
            if (status == 401) onUnauthorized()
            error = if (status == 403) Res.string.deliveries_blocked else Res.string.deliveries_error
        } finally {
            if (mine == ticket[0]) loading = false
        }
    }

    // Anexo expirado (404): recarrega a lista uma vez; só depois a linha diz que o item mudou.
    val expired = center.items.filter { it.key.startsWith("delivery:") && it.errorStatus == 404 && !it.reloadRequested }
    LaunchedEffect(expired.size) {
        if (expired.isNotEmpty()) { expired.forEach { it.reloadRequested = true }; refresh++ }
    }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        DownloadActionGate { run, denied ->
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().padding(horizontal = 16.dp).testTag("deliveries-sheet"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.deliveries_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { refresh++ }, enabled = !loading) { Text(stringResource(Res.string.deliveries_refresh)) }
                    TextButton(onClick = onClose) { Text(stringResource(Res.string.files_close)) }
                }
                val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                if (denied) Text(stringResource(Res.string.files_permission_denied), live, color = MaterialTheme.colorScheme.error)
                val failure = error
                val hasData = loaded || files.isNotEmpty()
                if (hasData && loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (hasData && failure != null) Row(live, verticalAlignment = Alignment.CenterVertically) {
                    Text("${stringResource(failure)} ${stringResource(Res.string.files_stale)}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { refresh++ }) { Text(stringResource(Res.string.files_retry)) }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val statusModifier = Modifier.align(Alignment.Center).then(live)
                    when {
                        !hasData && failure != null -> Column(statusModifier, horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(failure), color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { refresh++ }) { Text(stringResource(Res.string.files_retry)) }
                        }
                        !hasData -> Column(statusModifier, horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Text(stringResource(Res.string.deliveries_loading))
                        }
                        files.isEmpty() -> Text(stringResource(Res.string.deliveries_empty), statusModifier)
                        else -> LazyColumn(Modifier.fillMaxSize()) {
                            items(files, key = { it.second.id }) { (delivery, attachment) ->
                                val key = "delivery:${attachment.id}"
                                val show = { preview = Artifact(key, attachment.name) }
                                val action = if (canPreview) Modifier.clickable(onClickLabel = stringResource(Res.string.files_preview), onClick = show) else Modifier
                                Row(Modifier.fillMaxWidth().then(action).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(attachment.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        attachment.caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                        Text(
                                            listOfNotNull(platformEntryTime(delivery.finishedAt, uiNowMillis()), delivery.headline.ifBlank { null }).joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (canPreview) TextButton(onClick = show) { Text(stringResource(Res.string.files_preview)) }
                                    FileActions(center, key, attachment.name, "deliveries-download:${attachment.name}", run) {
                                        // Anexo expirado (404): recarrega a lista uma vez; a linha do download explica.
                                        center.start(key, attachment.name)
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
                FileDownloads(center, run)
            }
            preview?.let { ArtifactDialog(api, center, it, onUnauthorized) { preview = null } }
        }
    }
}
