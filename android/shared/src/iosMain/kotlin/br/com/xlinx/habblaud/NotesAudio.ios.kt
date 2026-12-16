package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberNotesAudio(origin: String): NotesAudio? = null

@Composable
internal actual fun rememberNotesMicrophone(onGranted: () -> Unit, onDenied: () -> Unit): () -> Unit = onDenied
