// shortcut: o Compose 1.12.2 no iOS não expõe o texto selecionado nem aceita ⌘C (KeyMapping.ios devolve null para
// COPY), e o Copiar do menu Editar do Mac não chega à seleção. Lemos o registro interno do SelectionContainer; ao
// subir o Compose, conferir se LocalSelectionRegistrar, SelectionRegistrarImpl.subselections e Selectable.getText()
// ainda existem, ou trocar por API pública se surgir.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package br.com.xlinx.habblaud

import androidx.compose.foundation.text.selection.LocalSelectionRegistrar
import androidx.compose.foundation.text.selection.SelectionRegistrarImpl
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.layout.findRootCoordinates
import platform.Foundation.NSProcessInfo
import platform.Foundation.iOSAppOnMac
import platform.Foundation.macCatalystApp
import platform.UIKit.UIPasteboard

private val runsOnMac: Boolean = NSProcessInfo.processInfo.let { it.macCatalystApp || it.iOSAppOnMac }

/**
 * Registros dos SelectionContainer na tela, o da seleção mais recente por último; só a thread principal mexe
 * (composição e menu do UIKit).
 */
private val registrars = mutableSetOf<SelectionRegistrarImpl>()

@Composable
actual fun SelectionCopyHook() {
    if (!runsOnMac) return
    val registrar = LocalSelectionRegistrar.current as? SelectionRegistrarImpl ?: return
    DisposableEffect(registrar) {
        registrars += registrar
        onDispose { registrars -= registrar }
    }
    LaunchedEffect(registrar) {
        snapshotFlow { registrar.subselections }.collect {
            if (it.isNotEmpty() && registrars.remove(registrar)) registrars += registrar
        }
    }
}

/**
 * Texto selecionado: trechos de cada texto do container na ordem visual, um por linha, como o getSelectedText do
 * SelectionManager. A ordem vem de registrar.sort; a raiz da composição serve de referência comum às posições,
 * no lugar das coordenadas do container (o gancho fica dentro dele e não as vê).
 */
private fun selectedText(): String? {
    for (registrar in registrars.reversed()) {
        val subselections = registrar.subselections
        if (subselections.isEmpty()) continue
        val root = registrar.selectables.firstNotNullOfOrNull { it.getLayoutCoordinates()?.takeIf { c -> c.isAttached } }
            ?.findRootCoordinates() ?: continue
        val text = registrar.sort(root).mapNotNull { selectable ->
            val selection = subselections[selectable.selectableId] ?: return@mapNotNull null
            val full = selectable.getText().text
            val start = minOf(selection.start.offset, selection.end.offset).coerceIn(0, full.length)
            val end = maxOf(selection.start.offset, selection.end.offset).coerceIn(0, full.length)
            full.substring(start, end).takeIf { it.isNotEmpty() }
        }.joinToString("\n")
        if (text.isNotEmpty()) return text
    }
    return null
}

/** Editar › Copiar (⌘C) no Mac: há texto selecionado fora dos campos de texto? */
fun canCopySelection(): Boolean = runsOnMac && selectedText() != null

fun performCopySelection(): Boolean {
    val text = selectedText() ?: return false
    UIPasteboard.generalPasteboard.string = text
    return true
}
