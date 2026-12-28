package br.com.xlinx.habblaud

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal class NotesAudio(val audio: LiveAudio, val voice: () -> Pair<String, Float>)

@Composable
internal expect fun rememberNotesAudio(origin: String): NotesAudio?

@Composable
internal expect fun rememberNotesMicrophone(onGranted: () -> Unit, onDenied: () -> Unit): () -> Unit

// Trechos curtos também reduzem o risco de ultrapassar o limite de duração do áudio.
internal fun noteSpeechChunks(text: String): Sequence<String> = sequence {
    val limit = 180
    var start = 0
    while (start < text.length) {
        if (text[start].isWhitespace()) { start++; continue }
        var end = minOf(start + limit, text.length)
        if (end < text.length) {
            val breakAt = if (text[end].isWhitespace()) null
                else (end - 1 downTo start + limit / 2).firstOrNull { text[it].isWhitespace() }
            if (breakAt != null) end = breakAt
            else if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        }
        yield(text.substring(start, end).trimEnd())
        start = end
    }
}

// As partes intactas conservam a origem; o trecho substituído é digitado.
internal class NoteDraft {
    private val spoken = BooleanArray(NOTE_MAX_TEXT)
    var text by mutableStateOf("")
        private set

    fun edit(next: String) {
        if (next.length > NOTE_MAX_TEXT) return
        val length = minOf(text.length, next.length)
        var prefix = 0
        while (prefix < length && text[prefix] == next[prefix]) prefix++
        var suffix = 0
        while (suffix < length - prefix && text[text.lastIndex - suffix] == next[next.lastIndex - suffix]) suffix++
        spoken.copyInto(spoken, next.length - suffix, text.length - suffix, text.length)
        spoken.fill(false, prefix, next.length - suffix)
        text = next
    }

    fun append(transcript: String) {
        val separator = if (text.isNotEmpty() && !text.last().isWhitespace()) " " else ""
        val available = NOTE_MAX_TEXT - text.length - separator.length
        if (available <= 0) return
        val snippet = transcript.trim().take(available).let {
            if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it
        }
        if (snippet.isBlank()) return
        val start = text.length + separator.length
        val end = start + snippet.length
        spoken.fill(false, text.length, start)
        spoken.fill(true, start, end)
        text += separator + snippet
    }

    fun mainlySpoken(): Boolean {
        var count = 0
        var voice = 0
        text.forEachIndexed { index, char ->
            if (!char.isWhitespace()) {
                count++
                if (spoken[index]) voice++
            }
        }
        return voice > count / 2
    }
}

/**
 * Botão de Anotações da lista: tocar abre a tela; segurar dita uma anotação ali mesmo.
 * A gravação termina no silêncio ou ao tocar de novo, e a nota é salva sem sair da lista.
 */
@Composable
internal fun NotesFab(api: HabblaudApi, liveActive: Boolean, onOpen: () -> Unit, onUnauthorized: () -> Unit, trailing: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val media = rememberNotesAudio(api.origin)
    var wave by remember(api) { mutableStateOf<VoiceWave?>(null) }
    var job by remember(api) { mutableStateOf<Job?>(null) }
    var status by remember(api) { mutableStateOf<StringResource?>(null) }
    var failed by remember(api) { mutableStateOf(false) }
    LaunchedEffect(liveActive) { if (liveActive) job?.cancel() }
    LifecycleStartEffect(api) { onStopOrDispose { job?.cancel() } }
    LaunchedEffect(status) { if (status != null) { delay(4_000); status = null } }
    fun show(message: StringResource, error: Boolean) { status = message; failed = error }
    val record = rememberNotesMicrophone(
        onGranted = {
            if (media != null && job == null && !liveActive) {
                status = null
                val next = VoiceWave()
                val launched = scope.launch(start = CoroutineStart.LAZY) {
                    var saving = false
                    try {
                        val draft = NoteDraft()
                        draft.append(media.audio.record(next, api::liveListen))
                        if (draft.text.isBlank()) show(Res.string.notes_nothing_heard, true)
                        else {
                            saving = true
                            api.createNote(draft.text, spoken = true)
                            show(Res.string.notes_saved, false)
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (e is ApiException && e.status == 401) onUnauthorized()
                        show(when {
                            e is ApiException && e.status == 409 -> Res.string.notes_limit
                            saving -> Res.string.notes_save_error
                            else -> Res.string.notes_audio_error
                        }, true)
                    } finally { wave = null; job = null }
                }
                wave = next
                job = launched
                launched.start()
            }
        },
        onDenied = { show(Res.string.notes_mic_denied, true) },
    )
    val current = wave
    val canDictate = media != null && current == null
    val openLabel = stringResource(Res.string.notes_title)
    val holdLabel = stringResource(Res.string.notes_record)
    val stopLabel = stringResource(Res.string.notes_stop_recording)
    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val message = status
        if (current != null || message != null) Surface(Modifier.widthIn(max = 280.dp), shape = MaterialTheme.shapes.medium, tonalElevation = 3.dp, shadowElevation = 3.dp) {
            Column(Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                if (current != null) {
                    Text(stringResource(if (current.transcribing) Res.string.notes_transcribing else Res.string.notes_recording), style = MaterialTheme.typography.labelMedium)
                    if (!current.transcribing) current.Draw(Modifier.width(220.dp).height(16.dp))
                    if (current.partial.isNotBlank()) Text(current.partial, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                } else if (message != null) Text(stringResource(message), style = MaterialTheme.typography.bodySmall,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(Modifier.size(56.dp).testTag("notes-fab"), shape = FloatingActionButtonDefaults.shape,
                color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer, shadowElevation = 6.dp) {
                Box(Modifier.fillMaxSize().semantics { contentDescription = if (current != null) stopLabel else openLabel }.combinedClickable(
                    role = Role.Button,
                    onClickLabel = if (current != null) stopLabel else openLabel,
                    onLongClickLabel = holdLabel.takeIf { canDictate },
                    onLongClick = { if (liveActive) show(Res.string.notes_live_active, true) else if (canDictate) record() },
                    onClick = { if (current != null) current.stopRequested = true else onOpen() },
                ), contentAlignment = Alignment.Center) {
                    Icon(if (current != null) Icons.Default.Stop else Icons.Default.EditNote, contentDescription = null)
                }
            }
            trailing()
        }
    }
}

/** Recarrega até conseguir (falha de rede tenta de novo); 401 desiste e avisa. Cancelada quando a revisão muda ou a tela fecha. */
internal suspend fun reloadNotes(load: suspend () -> List<Note>, unauthorized: () -> Unit, retryMs: Long = 5_000): List<Note>? {
    while (true) {
        try { return load() }
        catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is ApiException && e.status == 401) { unauthorized(); return null }
            delay(retryMs)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotesScreen(api: HabblaudApi, revision: Long?, liveActive: Boolean, onUnauthorized: () -> Unit, onClose: () -> Unit) {
    PlatformBackHandler(onBack = onClose)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val media = rememberNotesAudio(api.origin)
    val draft = remember(api) { NoteDraft() }
    var notes by remember(api) { mutableStateOf<List<Note>?>(null) }
    var loadAttempt by remember(api) { mutableIntStateOf(0) }
    var error by remember(api) { mutableStateOf<StringResource?>(null) }
    var loading by remember(api) { mutableStateOf(true) }
    var saving by remember(api) { mutableStateOf(false) }
    var edit by remember(api) { mutableStateOf<Note?>(null) }
    var editText by remember(api) { mutableStateOf("") }
    var remove by remember(api) { mutableStateOf<Note?>(null) }
    var audioJob by remember(api) { mutableStateOf<Job?>(null) }
    var playing by remember(api) { mutableStateOf<String?>(null) }
    var recording by remember(api) { mutableStateOf<VoiceWave?>(null) }

    fun report(e: Exception, fallback: StringResource) {
        if (e is CancellationException) throw e
        if (e is ApiException && e.status == 401) onUnauthorized()
        error = fallback
    }
    LaunchedEffect(api, loadAttempt) {
        loading = true
        error = null
        try { notes = api.notes() }
        catch (e: Exception) {
            report(e, if (e is ApiException && e.status == 404) Res.string.notes_unsupported else Res.string.notes_load_error)
        } finally { loading = false }
    }
    // Outro cliente gravou: recarrega sem tirar a lista da tela; a primeira revisão só registra a atual.
    var seenRevision by remember(api) { mutableStateOf(revision) }
    LaunchedEffect(api, revision) {
        if (revision == null || revision == seenRevision) return@LaunchedEffect
        if (seenRevision == null) { seenRevision = revision; return@LaunchedEffect }
        if (loading) { seenRevision = revision; loadAttempt++; return@LaunchedEffect } // a carga em curso pode ter saído antes da gravação
        // A revisão só conta como vista depois do GET: o stream repete a mesma ao reconectar e não dispararia de novo.
        reloadNotes({ api.notes() }, onUnauthorized)?.let { notes = it; seenRevision = revision }
    }
    LaunchedEffect(liveActive) { if (liveActive) audioJob?.cancel() }
    LifecycleStartEffect(api) { onStopOrDispose { audioJob?.cancel() } }

    fun mutate(operation: suspend () -> Unit) {
        if (saving) return
        saving = true
        error = null
        scope.launch {
            try { operation() }
            catch (e: Exception) {
                report(e, if (e is ApiException && e.status == 409) Res.string.notes_limit else Res.string.notes_save_error)
            } finally { saving = false }
        }
    }
    fun useAudio(operation: suspend (NotesAudio) -> Unit) {
        if (media == null || audioJob != null || liveActive) return
        error = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try { operation(media) }
            catch (e: Exception) { report(e, Res.string.notes_audio_error) }
            finally { playing = null; recording = null; audioJob = null }
        }
        audioJob = job
        job.start()
    }
    fun saveDraft() = mutate {
        val note = api.createNote(draft.text, draft.mainlySpoken())
        notes = listOf(note) + (notes ?: emptyList())
        draft.edit("")
    }
    val record = rememberNotesMicrophone(
        onGranted = {
            if (!saving && draft.text.length < NOTE_MAX_TEXT) useAudio { service ->
                val wave = VoiceWave()
                recording = wave
                val heard = service.audio.record(wave, api::liveListen)
                if (heard.isBlank()) error = Res.string.notes_nothing_heard
                else {
                    draft.append(heard)
                    // Ditado salva sozinho; o texto digitado antes entra na mesma anotação.
                    saveDraft()
                }
            }
        },
        onDenied = { error = Res.string.notes_mic_denied },
    )
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(Res.string.notes_title)) }, navigationIcon = {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.back_sessions)) }
            })
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            if (edit == null && remove == null) error?.let { NotesError(it, Modifier.padding(12.dp)) }
            val current = notes
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (current == null) {
                if (error != Res.string.notes_unsupported) TextButton(onClick = { loadAttempt++ }) { Text(stringResource(Res.string.skills_retry)) }
            } else LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "draft") {
                    var overLimit by remember(draft.text) { mutableStateOf(false) }
                    OutlinedTextField(draft.text, { if (it.length > NOTE_MAX_TEXT) overLimit = true else draft.edit(it) }, Modifier.fillMaxWidth(), enabled = !saving,
                        label = { Text(stringResource(Res.string.notes_new)) }, minLines = 2, maxLines = 4,
                        supportingText = if (overLimit) { { Text(stringResource(Res.string.text_limit, NOTE_MAX_TEXT)) } } else null, isError = overLimit)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (media != null) {
                            val wave = recording
                            IconButton(
                                onClick = { if (wave != null) wave.stopRequested = true else record() },
                                enabled = wave != null || (audioJob == null && !liveActive && !saving && draft.text.length < NOTE_MAX_TEXT),
                            ) {
                                Icon(if (wave != null) Icons.Default.Stop else Icons.Default.Mic,
                                    stringResource(if (wave != null) Res.string.notes_stop_recording else Res.string.notes_record))
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            recording?.let { wave ->
                                Text(stringResource(if (wave.transcribing) Res.string.notes_transcribing else Res.string.notes_recording),
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelMedium)
                                if (!wave.transcribing) wave.Draw(Modifier.fillMaxWidth().height(16.dp))
                                if (wave.partial.isNotBlank()) Text(wave.partial, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                            }
                        }
                        Button(enabled = !saving && recording == null && draft.text.isNotBlank(), onClick = ::saveDraft) {
                            Text(stringResource(Res.string.notes_save))
                        }
                    }
                    if (liveActive) Text(stringResource(Res.string.notes_live_active), style = MaterialTheme.typography.bodySmall)
                }
                if (current.isEmpty()) item { Text(stringResource(Res.string.notes_empty)) }
                items(current, key = { it.id }) { note ->
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Row {
                            if (media != null) {
                                val active = playing == note.id
                                IconButton(enabled = active || (audioJob == null && !liveActive), onClick = {
                                    if (active) audioJob?.cancel()
                                    else useAudio { service ->
                                        playing = note.id
                                        val (voice, speed) = service.voice()
                                        for (chunk in noteSpeechChunks(note.text.replace('\u0000', ' '))) {
                                            service.audio.play(api.liveSpeak(chunk, voice, speed), { false }) {}
                                        }
                                    }
                                }) { Icon(if (active) Icons.Default.Stop else Icons.Default.PlayArrow,
                                    stringResource(if (active) Res.string.notes_stop_playing else Res.string.notes_play)) }
                            }
                            IconButton(onClick = { clipboard.setText(AnnotatedString(note.text)) }) {
                                Icon(Icons.Default.ContentCopy, stringResource(Res.string.copy))
                            }
                            IconButton(enabled = !saving, onClick = { error = null; editText = note.text; edit = note }) {
                                Icon(Icons.Default.Edit, stringResource(Res.string.notes_edit))
                            }
                            IconButton(enabled = !saving, onClick = { error = null; remove = note }) {
                                Icon(Icons.Default.Delete, stringResource(Res.string.notes_delete))
                            }
                        }
                        Text(note.text, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
                    }
                }
            }
        }
    }
    edit?.let { note ->
        AlertDialog(
            onDismissRequest = { if (!saving) edit = null },
            title = { Text(stringResource(Res.string.notes_edit)) },
            text = {
                Column {
                    var overLimit by remember(editText) { mutableStateOf(false) }
                    OutlinedTextField(editText, { if (it.length <= NOTE_MAX_TEXT) editText = it else overLimit = true }, enabled = !saving,
                        label = { Text(stringResource(Res.string.notes_text)) }, minLines = 2, maxLines = 6,
                        supportingText = if (overLimit) { { Text(stringResource(Res.string.text_limit, NOTE_MAX_TEXT)) } } else null, isError = overLimit)
                    error?.let { NotesError(it) }
                }
            },
            confirmButton = {
                TextButton(enabled = !saving && editText.isNotBlank(), onClick = {
                    mutate {
                        val changed = api.editNote(note.id, editText)
                        notes = notes?.map { if (it.id == changed.id) changed else it }
                        edit = null
                    }
                }) { Text(stringResource(Res.string.notes_save)) }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { edit = null }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
    remove?.let { note ->
        AlertDialog(
            onDismissRequest = { if (!saving) remove = null },
            title = { Text(stringResource(Res.string.notes_delete_confirm)) },
            text = error?.let { resource -> { NotesError(resource) } },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    mutate {
                        api.deleteNote(note.id)
                        if (playing == note.id) audioJob?.cancel()
                        notes = notes?.filterNot { it.id == note.id }
                        remove = null
                    }
                }) { Text(stringResource(Res.string.notes_delete)) }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { remove = null }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
}

@Composable
private fun NotesError(resource: StringResource, modifier: Modifier = Modifier) {
    Text(stringResource(resource), modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}
