package br.com.xlinx.habblaud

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

/** Só os arquivos entregues na sessão aberta, do mais recente para o mais antigo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeliveriesSheet(api: HabblaudApi, selected: SessionItem, onUnauthorized: () -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val downloads = remember { mutableStateListOf<FileDownload>() }
    var files by remember { mutableStateOf<List<Pair<Delivery, DeliveryAttachment>>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<StringResource?>(null) }
    LaunchedEffect(api, selected.key, refresh) {
        loading = true
        error = null
        try {
            files = deliveriesOf(api.deliveries(), selected.key).flatMap { delivery -> delivery.attachments.map { delivery to it } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val status = (e as? ApiException)?.status
            if (status == 401) onUnauthorized()
            error = if (status == 403) Res.string.deliveries_blocked else Res.string.deliveries_error
        } finally {
            loading = false
        }
    }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        DownloadPermissionGate { allowed, request ->
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().padding(horizontal = 16.dp).testTag("deliveries-sheet"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(Res.string.deliveries_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { refresh++ }, enabled = !loading) { Text(stringResource(Res.string.deliveries_refresh)) }
                    TextButton(onClick = onClose) { Text(stringResource(Res.string.files_close)) }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val failure = error
                    val statusModifier = Modifier.align(Alignment.Center).semantics { liveRegion = LiveRegionMode.Polite }
                    when {
                        loading -> Column(statusModifier, horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Text(stringResource(Res.string.deliveries_loading))
                        }
                        failure != null -> Text(stringResource(failure), statusModifier, color = MaterialTheme.colorScheme.error)
                        files.isEmpty() -> Text(stringResource(Res.string.deliveries_empty), statusModifier)
                        else -> LazyColumn(Modifier.fillMaxSize()) {
                            items(files, key = { it.second.id }) { (delivery, attachment) ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(attachment.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        attachment.caption?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                        Text(
                                            listOfNotNull(platformEntryTime(delivery.finishedAt, uiNowMillis()), delivery.headline.ifBlank { null }).joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    TextButton(
                                        enabled = downloads.none { it.key == attachment.id && it.running },
                                        onClick = {
                                            if (!allowed) {
                                                request()
                                            } else {
                                                val item = FileDownload(attachment.id, attachment.name)
                                                downloads.add(0, item)
                                                scope.startFileDownload(item, onUnauthorized) { write, progress ->
                                                    api.downloadDelivery(attachment.id, write, progress)
                                                }
                                            }
                                        },
                                        modifier = Modifier.testTag("deliveries-download:${attachment.name}"),
                                    ) { Text(stringResource(Res.string.deliveries_download)) }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
                FileDownloads(downloads)
            }
        }
    }
}
