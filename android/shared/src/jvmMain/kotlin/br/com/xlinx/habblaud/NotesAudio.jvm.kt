package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
internal actual fun rememberNotesAudio(origin: String): NotesAudio? =
    remember(origin) { NotesAudio(DesktopLiveAudio()) { desktopLiveVoice(origin, null) } }

@Composable
internal actual fun rememberNotesMicrophone(onGranted: () -> Unit, onDenied: () -> Unit): () -> Unit = onGranted
