package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import br.com.xlinx.habblaud.data.SessionKey

internal class SessionAttachmentPicker(val open: Boolean, val pick: (SessionKey) -> Unit)

/**
 * O Android pode recriar a tela (ou o processo) com o seletor aberto, e o resultado chega antes de a conversa voltar.
 * Por isso o pedido e os arquivos ficam salvos até [current] ser de novo a conversa que os pediu.
 */
@Composable
internal fun rememberSessionAttachmentPicker(
    current: SessionKey?,
    select: (List<String>) -> Unit,
    picker: @Composable ((List<String>) -> Unit) -> () -> Unit = { rememberAttachmentPicker(it) },
): SessionAttachmentPicker {
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var picked by rememberSaveable { mutableStateOf(ArrayList<String>()) }
    val launch = picker { uris -> if (uris.isEmpty()) target = null else picked = ArrayList(uris) }
    val ready = picked.isNotEmpty() && current?.serialize() == target
    LaunchedEffect(ready) {
        if (ready) {
            select(picked)
            picked = ArrayList()
            target = null
        }
    }
    return SessionAttachmentPicker(target != null && picked.isEmpty()) { key ->
        target = key.serialize()
        picked = ArrayList()
        launch()
    }
}
