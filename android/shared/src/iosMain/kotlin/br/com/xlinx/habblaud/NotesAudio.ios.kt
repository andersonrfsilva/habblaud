package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
internal actual fun rememberNotesAudio(origin: String): NotesAudio? =
    remember(origin) { NotesAudio(IosLiveAudio()) { IosVoicePreferences().voice(origin, null) } }

@Composable
internal actual fun rememberNotesMicrophone(onGranted: () -> Unit, onDenied: () -> Unit): () -> Unit =
    { requestMicrophone { if (it) onGranted() else onDenied() } }
