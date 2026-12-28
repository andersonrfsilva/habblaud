package br.com.xlinx.habblaud

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.InputChip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalCursorBlinkEnabled
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.ComposerState
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.MAX_ATTACHMENTS
import br.com.xlinx.habblaud.data.MESSAGE_TEXT_LIMIT
import br.com.xlinx.habblaud.data.ReadingController
import br.com.xlinx.habblaud.data.ReadingState
import br.com.xlinx.habblaud.data.SessionItem
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.SkillAccount
import br.com.xlinx.habblaud.data.SkillCommand
import br.com.xlinx.habblaud.data.SkillDraft
import br.com.xlinx.habblaud.data.SkillHistory
import br.com.xlinx.habblaud.data.composerTools
import br.com.xlinx.habblaud.data.controlKinds
import br.com.xlinx.habblaud.data.controlPending
import br.com.xlinx.habblaud.data.decodeSkillDraft
import br.com.xlinx.habblaud.data.errorReason
import br.com.xlinx.habblaud.data.hasCommand
import br.com.xlinx.habblaud.data.insertCommand
import br.com.xlinx.habblaud.data.queueTexts
import br.com.xlinx.habblaud.data.shownInQueue
import br.com.xlinx.habblaud.data.skillAgent
import br.com.xlinx.habblaud.data.stopPending
import br.com.xlinx.habblaud.data.supportsSkills
import br.com.xlinx.habblaud.data.skillCommand
import br.com.xlinx.habblaud.data.slashName
import br.com.xlinx.habblaud.data.supportsSessionControl
import br.com.xlinx.habblaud.data.validSlash
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MessageComposer(
    selected: SessionItem,
    state: ReadingState,
    composer: ComposerState,
    controller: ReadingController,
    api: HabblaudApi,
    store: LocalStateStore,
    scope: CoroutineScope,
    loginRequired: Boolean,
    conversationVisible: Boolean,
    findOpen: Boolean,
    pickerOpen: Boolean,
    onAttach: () -> Unit,
    onUnauthorized: () -> Unit,
    onStickToEnd: () -> Unit,
) {
    val agentId = selected.agentId
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) composerArea@{
        val enabled = agentId != null && selected.canMessage && state.messagesAllowed && state.messageGuard && state.connection == "connected"
        if (selected.key.provider == "commandcode") LaunchedEffect(selected.key, selected.status, state.entries, composer.stopAcknowledged) {
            controller.messages.observe(selected.key, selected.status, state.entries)
        }
        val stopPending = composer.stopPending(selected)
        val tools = composerTools(selected.key.provider)
        val tokens = selected.contextTokens
        val window = selected.contextWindow
        val fraction = if (reliableContext(selected.key.provider, tokens, window)) {
            (tokens!!.toFloat() / window!!).coerceIn(0f, 1f)
        } else null
        val contextLabel = fraction?.let {
            stringResource(Res.string.context_usage, (it * 100).toInt(), tokens!! / 1000, window!! / 1000)
        }
        // Segurar o clipe libera contexto: shake onde o servidor o tem, /compact nos demais.
        val compacts = "compact" in controlKinds(selected.key.provider)
        val freeLabel = stringResource(if (compacts) Res.string.compact else Res.string.shake)
        var confirmFree by remember(selected.key) { mutableStateOf(false) }
        val canFree = enabled && tools
        if (confirmFree && canFree) {
            // O servidor recusa /compact no meio de um turno.
            val waitTurn = compacts && selected.status != "idle"
            AlertDialog(
                onDismissRequest = { confirmFree = false },
                title = { Text(freeLabel) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(if (compacts) Res.string.compact_confirm else Res.string.shake_confirm))
                        contextLabel?.let { Text(it) }
                        if (waitTurn) Text(stringResource(Res.string.compact_wait))
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmFree = false
                            if (controller.messages.state.value.key == selected.key) {
                                if (compacts) controller.messages.compact(agentId!!) else controller.messages.shake(agentId!!)
                            }
                        },
                        enabled = !waitTurn && !(compacts && composer.controlPending),
                    ) { Text(stringResource(if (compacts) Res.string.compact_short else Res.string.confirm)) }
                },
                dismissButton = { TextButton(onClick = { confirmFree = false }) { Text(stringResource(Res.string.cancel)) } }
            )
        }
        val liveEntry = key(controller, selected.key, agentId) {
            LiveControls(
                controller, state, composer, selected,
                agentId != null && conversationVisible && !findOpen && !loginRequired && !pickerOpen,
                scope, onStickToEnd,
            )
        }
        if (liveEntry?.active == true) return@composerArea
        val startLive = liveEntry?.start
        composer.progress?.let { Text(stringResource(Res.string.attachment_progress, it), style = MaterialTheme.typography.bodySmall) }
        if (!state.accessReady) {
            if (state.connection != "connected" && state.connection != "reconnecting") ChatBanner(stringResource(Res.string.reading_offline))
        } else if (!state.messagesAllowed) ChatBanner(stringResource(Res.string.messages_blocked))
        else if (!state.messageGuard) ChatBanner(stringResource(Res.string.message_guard_required))
        else if (agentId != null && !selected.canMessage) ChatBanner(stringResource(Res.string.message_unavailable))
        if (supportsSessionControl(selected.key.provider)) {
            val controlReason = errorReason(composer.controlError?.takeUnless { it == "unknown" || it == "failed" || it == "confirm" } ?: composer.control?.error)
            if (stopPending) Text(stringResource(Res.string.stop_ack))
            composer.control?.takeUnless { it.status == "delivered" || (it.status == "failed" && controlReason != null) }?.let { control ->
                Text(stringResource(when (control.status) {
                    "queued", "sent" -> Res.string.stop_pending
                    "failed" -> Res.string.stop_failed
                    else -> Res.string.stop_unknown
                }))
            }
            controlReason?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (composer.controlError == "failed" && controlReason == null) Text(stringResource(Res.string.stop_failed), color = MaterialTheme.colorScheme.error)
            if (composer.controlError == "confirm") AlertDialog(
                onDismissRequest = { controller.messages.dismissControlConfirmation() },
                title = { Text(stringResource(stopLabel(selected.key.provider, selected.stopNow))) },
                text = { Text(stringResource(Res.string.stop_unknown)) },
                confirmButton = {
                    TextButton(onClick = {
                        if (controller.messages.state.value.key == selected.key) {
                            controller.messages.interrupt(agentId!!, confirmed = true)
                        }
                    }) { Text(stringResource(Res.string.confirm)) }
                },
                dismissButton = { TextButton(onClick = { controller.messages.dismissControlConfirmation() }) { Text(stringResource(Res.string.cancel)) } }
            )
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            composer.draft.attachments.forEach { attachment ->
                val removeLabel = stringResource(Res.string.attachment_remove)
                InputChip(selected = false, onClick = { controller.messages.remove(attachment) }, label = { Text(attachment.name, maxLines = 1) }, trailingIcon = { Icon(Icons.Default.Close, contentDescription = removeLabel, modifier = Modifier.size(18.dp)) })
                if (attachment.uri in composer.unavailable) Text(stringResource(Res.string.attachment_reselect), color = MaterialTheme.colorScheme.error)
                else if (!attachment.persistent) Text(stringResource(Res.string.attachment_temporary), style = MaterialTheme.typography.bodySmall)
            }
        }
        composer.operation?.takeUnless { it.status == "delivered" || it.shownInQueue(selected) || (it.status == "unknown" && !composer.showUnknownOperation) }?.let { operation ->
            ChatBanner(errorReason(operation.error)?.takeIf { operation.status == "failed" } ?: stringResource(when (operation.status) {
                "queued" -> Res.string.message_queued
                "sent" -> Res.string.message_sent
                "failed" -> Res.string.message_failed
                else -> Res.string.message_unknown
            }), Modifier.testTag("message-status-${operation.status}"))
        }
        composer.queueTexts(selected).forEach {
        ChatBanner(if (it.isBlank()) stringResource(Res.string.message_session_queue_attachment) else stringResource(Res.string.message_session_queue, it.take(200)))
    }
        composer.commandResult?.let { result ->
            LaunchedEffect(result) { if (result.status == "sent") { delay(4000); controller.messages.dismissCommandResult() } }
            val what = stringResource(when (result.kind) { "model" -> Res.string.model_menu; "thinking" -> Res.string.thinking_menu; "compact" -> Res.string.compact; "slash" -> Res.string.slash_command; else -> Res.string.shake_short })
            ChatBanner(result.error?.let { "$what: $it" } ?: stringResource(when (result.status) { "pending" -> Res.string.command_pending; "sent" -> Res.string.command_sent; "failed" -> Res.string.command_failed; else -> Res.string.command_unknown }, what))
        }
        val inputFocus = remember(selected.key) { FocusRequester() }
        var fieldValue by remember(selected.key) { mutableStateOf(TextFieldValue()) }
        val draftText = composer.draft.text
        val skills = supportsSkills(selected.key.provider)
    val draft = remember(skills, draftText) {
            if (skills) decodeSkillDraft(draftText) else SkillDraft(emptyList(), draftText)
        }
        val inputValue = if (fieldValue.text == draft.body) fieldValue else TextFieldValue(draft.body, TextRange(draft.body.length))
        SideEffect { if (inputValue != fieldValue) fieldValue = inputValue }
        val skillAgent = state.skillAgent(selected)?.takeIf {
            !loginRequired && !composer.loading && !composer.sending
        }
        var editingSkill by remember(selected.key, skillAgent) { mutableStateOf(false) }
        val command = if (editingSkill && inputValue.selection.collapsed)
            skillCommand(inputValue.text, inputValue.selection.end) else null
        // Sem `commands` na resposta (servidor ou mod antigo), `/` segue oferecendo só skills.
        val candidate = if (skillAgent != null && tools) slashName(draft.body) else null
        val loaded = if (skillAgent != null && (command != null || candidate != null)) {
            key(selected.key, skillAgent) {
                rememberSkillCatalog(api, selected, skillAgent, store, onUnauthorized)
            }
        } else null
        val catalog = loaded?.first.orEmpty()
        val slash = catalog.hasCommand(candidate)
        val resolving = candidate != null && loaded == null
        val validCommand = (candidate != null || command?.start == 0) && draft.names.isEmpty() &&
            composer.draft.attachments.isEmpty() && validSlash(draft.body)
        if (slash) ChatBanner(stringResource(if (validCommand) Res.string.slash_hint else Res.string.slash_invalid))
        val nested = if (editingSkill && command == null && candidate != null &&
            inputValue.selection.collapsed && inputValue.selection.end == candidate.length + 1 &&
            catalog.any { it.command && it.name.startsWith(candidate, ignoreCase = true) })
            SkillCommand(0, candidate) else null
        val token = (command ?: nested)?.takeUnless { slash && it.start != 0 }
        fun sendDraft(confirmed: Boolean = false) {
            val targetAgent = agentId ?: return
            val live = controller.messages.state.value
            if (live.key != selected.key || live.draft != composer.draft || resolving ||
                controller.state.value.skillAgent(selected) != skillAgent) return
            onStickToEnd()
            if (slash) controller.messages.slash(targetAgent, catalog, composer.draft)
            else controller.messages.send(targetAgent, confirmed)
        }
        composer.error?.let { error ->
            if (error != "confirm" && error != "confirm-close") {
                Text(composer.errorDetail ?: stringResource(when (error) { "storage" -> Res.string.storage_error; "attachment" -> Res.string.attachment_error; "attachments_expired" -> Res.string.attachments_expired; else -> Res.string.message_send_error }), color = MaterialTheme.colorScheme.error)
                TextButton(
                    onClick = { if (error == "send-close") { agentId?.let { onStickToEnd(); controller.messages.documentAndClose(it) } } else sendDraft() },
                    enabled = enabled && !composer.loading && !composer.sending && (error == "send-close" || (composer.unavailable.isEmpty() && (composer.draft.text.isNotBlank() || composer.draft.attachments.isNotEmpty()))),
                ) {
                    Text(stringResource(Res.string.confirm))
                }
            }
        }
        if (composer.error in setOf("confirm", "confirm-close") && agentId != null) AlertDialog(
            onDismissRequest = { controller.messages.dismissConfirmation() },
            title = { Text(stringResource(Res.string.message_retry_title)) },
            text = { Text(stringResource(Res.string.message_retry_warning)) },
            confirmButton = { TextButton(onClick = { if (composer.error == "confirm-close") { onStickToEnd(); controller.messages.documentAndClose(agentId, confirmed = true) } else sendDraft(confirmed = true) }) { Text(stringResource(Res.string.confirm)) } },
            dismissButton = { TextButton(onClick = { controller.messages.dismissConfirmation() }) { Text(stringResource(Res.string.cancel)) } }
        )
        var skillStorageError by remember(selected.key) { mutableStateOf(false) }
        fun editSkill(next: SkillDraft, cursor: Int, complete: Boolean = false) {
            editingSkill = complete
            fieldValue = TextFieldValue(next.body, TextRange(cursor))
            controller.messages.edit(text = next.encode())
            inputFocus.requestFocus()
        }
        if (skillStorageError) ChatBanner(stringResource(Res.string.storage_error))
        val completing = editingSkill && slash && validCommand && inputValue.selection == TextRange(draft.body.length) &&
            draft.body.getOrNull(candidate!!.length + 1) == ' '
        val skillKey = if (skillAgent != null && completing) {
            CompletionPicker(
                api, selected.key, skillAgent, draft.body,
                Modifier.weight(1f, fill = false), onDismiss = { editingSkill = false },
            ) { text ->
                val live = controller.messages.state.value
                if (editingSkill && fieldValue == inputValue && live.key == selected.key &&
                    live.draft == composer.draft && !live.loading && !live.sending &&
                    controller.state.value.skillAgent(selected) == skillAgent)
                    editSkill(draft.copy(body = text), text.length, complete = true)
            }
        } else if (skillAgent != null && token != null && loaded != null) {
            key(selected.key, skillAgent) {
                val account = SkillAccount(selected.key)
                val epoch = remember(account) { store.conversationEpoch(account.origin) }
                fun persistSkill(update: (SkillHistory) -> SkillHistory) {
                    scope.launch {
                        try { store.updateSkillHistory(account, epoch, update) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { skillStorageError = true }
                    }
                }
                val currentCommand = token
                SkillPicker(
                    catalog, loaded.second, currentCommand, Modifier.weight(1f, fill = false),
                    canInsert = {
                        if (it.command) validCommand && draft.insertCommand(currentCommand, it.name) != null
                        else draft.fits(currentCommand, it.name)
                    },
                    onDismiss = { editingSkill = false },
                    onChoose = { entry ->
                        val name = entry.name
                        val live = controller.messages.state.value
                        if (live.key == selected.key && live.draft.text == draftText && !live.loading && !live.sending &&
                            controller.state.value.skillAgent(selected) == skillAgent) {
                            if (entry.command && live.draft.attachments.isEmpty()) {
                                draft.insertCommand(currentCommand, name)?.let { editSkill(it, name.length + 2, complete = true) }
                            } else if (!entry.command) draft.choose(currentCommand, name)?.let { next ->
                                editSkill(next, currentCommand.start)
                                persistSkill { it.selected(name) }
                            }
                        }
                    },
                    onFavorite = { name, favorite -> persistSkill { it.favorite(name, favorite) } },
                )
            }
        } else null
        if (draft.names.isNotEmpty()) SkillChips(draft.names) { name ->
            val live = controller.messages.state.value
            if (live.key == selected.key && live.draft.text == draftText && !live.loading && !live.sending)
                editSkill(draft.copy(names = draft.names - name), inputValue.selection.end)
        }
        val showPredictions = state.connection == "connected" && !composer.loading && !composer.sending &&
            draftText.isEmpty() && composer.draft.attachments.isEmpty() && selected.predictions.isNotEmpty()
        fun acceptPrediction(text: String) {
            fieldValue = TextFieldValue(text, TextRange(text.length))
            controller.messages.edit(text = text)
            inputFocus.requestFocus()
        }
        // Fica composto mesmo sem previsões visíveis: o diálogo aberto não some se elas piscarem.
        key(selected.key) { PredictionChoices(selected.predictions, ::acceptPrediction, visible = showPredictions) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            val attachLabel = stringResource(Res.string.attach_files)
            val sendLabel = stringResource(Res.string.send_message)
            val stopLabel = stringResource(stopLabel(selected.key.provider, selected.stopNow))
            val showStop = supportsSessionControl(selected.key.provider) &&
                (selected.status in setOf("working", "busy", "shell") || selected.permission)
            val canStop = showStop && enabled && !composer.loading && !composer.sending &&
                composer.control?.status !in setOf("queued", "sent") && !stopPending
            val canAttach = agentId != null && state.connection == "connected" && !slash && !composer.loading && composer.draft.attachments.size < MAX_ATTACHMENTS
            fun currentSession() = controller.messages.state.value.key == selected.key
            fun attach() { if (currentSession()) onAttach() }
            fun stop() { val targetAgent = agentId ?: return; if (currentSession()) controller.messages.interrupt(targetAgent) }
            val canSend = enabled && !resolving && (if (slash) validCommand && !composer.controlPending else skillKey == null) &&
                !composer.loading && !composer.sending && composer.unavailable.isEmpty() &&
                (composer.draft.text.isNotBlank() || composer.draft.attachments.isNotEmpty())
            fun send() { if (canSend) sendDraft() }
            // Shift chega como tecla própria; o Return com Shift só aparece como ação Enviar (iOS).
            val shiftHeld = remember { booleanArrayOf(false) }
            // iOS/Mac: o Return do teclado físico chega pelo comando de tecla do AppDelegate (Shift+Return e colar não passam por ele).
            var inputFocused by remember { mutableStateOf(false) }
            PlatformShortcut(KeyShortcut.Send, enabled = inputFocused && skillKey == null && platformImeSends()) { send() }
            // Preso ao rascunho: qualquer mudança aceita, inclusive o envio, tira o aviso.
            var overLimit by remember(selected.key, draftText) { mutableStateOf(false) }
            val onInput: (TextFieldValue) -> Unit = { value ->
                if (value.text == draft.body) fieldValue = value
                else if (currentSession() && value.text.length <= MESSAGE_TEXT_LIMIT - (draftText.length - draft.body.length)) {
                    fieldValue = value
                    controller.messages.edit(text = draft.encode(value.text))
                    editingSkill = skillAgent != null && value.selection.collapsed &&
                        (skillCommand(value.text, value.selection.end) != null ||
                            (value.text.startsWith('/') && value.selection.end == value.text.length))
                    skillStorageError = false
                } else if (currentSession()) overLimit = true
            }
            MessageCursor(inputValue) { focusModifier, fieldColors ->
                TextField(
                    inputValue,
                    onInput,
                    Modifier.weight(1f).testTag("message-input").then(focusModifier).onFocusChanged { inputFocused = it.isFocused }
                        .focusRequester(inputFocus).onPreviewKeyEvent { event ->
                            shiftHeld[0] = event.isShiftPressed
                            if (completing && event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                                editingSkill = false
                                return@onPreviewKeyEvent true
                            }
                            if (event.type != KeyEventType.KeyDown || event.isShiftPressed) false
                            else if (skillKey?.invoke(event.key) == true) true
                            else if (!platformSendsOnEnter()) false
                            else when {
                                event.key == Key.Tab && showPredictions && !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed -> {
                                    acceptPrediction(selected.predictions.first())
                                    true
                                }
                                event.key == Key.Enter -> {
                                    if (canSend) send()
                                    true
                                }
                                else -> false
                            }
                        },
                    keyboardOptions = if (skillKey != null) KeyboardOptions(imeAction = ImeAction.Search, platformImeOptions = platformTextImeOptions())
                    else if (platformImeSends()) KeyboardOptions(imeAction = ImeAction.Send, platformImeOptions = platformTextImeOptions())
                    else KeyboardOptions(platformImeOptions = platformTextImeOptions()),
                    keyboardActions = KeyboardActions(onSearch = { skillKey?.invoke(Key.Enter) }, onSend = {
                        if (!shiftHeld[0]) send()
                        else inputValue.selection.let { at ->
                            onInput(TextFieldValue(inputValue.text.replaceRange(at.min, at.max, "\n"), TextRange(at.min + 1)))
                        }
                    }),
                    enabled = !composer.loading,
                    label = { Text(stringResource(Res.string.message_text)) },
                    supportingText = if (overLimit) { { Text(stringResource(Res.string.text_limit, MESSAGE_TEXT_LIMIT)) } }
                    else if (composer.draft.text.length >= 18000) { { Text("${composer.draft.text.length}/$MESSAGE_TEXT_LIMIT") } } else null,
                    isError = overLimit,
                    maxLines = if (skillKey != null) 2 else 6,
                    shape = RoundedCornerShape(24.dp),
                    colors = fieldColors,
                    leadingIcon = {
                        if (tools) {
                            ComposerGestureButton(
                                selected.key, attachLabel, freeLabel,
                                onTap = if (canAttach) ::attach else null,
                                onHold = if (fraction != null && canFree) { { if (currentSession()) confirmFree = true } } else null,
                                modifier = Modifier.testTag("composer-attach"),
                                context = contextLabel,
                            ) {
                                if (fraction != null) ContextRing(fraction, Modifier.size(34.dp))
                                Icon(
                                    Icons.Default.AttachFile, contentDescription = null,
                                    tint = LocalContentColor.current.let { if (canAttach) it else it.copy(alpha = 0.38f) },
                                )
                            }
                        } else {
                            IconButton(onClick = ::attach, enabled = canAttach, modifier = Modifier.semantics { contentDescription = attachLabel }) {
                                Icon(Icons.Default.AttachFile, contentDescription = null)
                            }
                        }
                    },
                    trailingIcon = if (!tools && fraction != null && contextLabel != null) { {
                        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            ContextRing(fraction, Modifier.size(20.dp).semantics { contentDescription = contextLabel })
                        }
                    } } else null,
                )
            }
            if (startLive != null && LocalDesktopWindow.current != null) {
                IconButton(onClick = startLive) {
                    Icon(Icons.Default.Mic, contentDescription = stringResource(Res.string.live))
                }
            }
            if (tools || startLive != null) {
                val colors = IconButtonDefaults.filledIconButtonColors()
                ComposerGestureButton(
                    selected.key, sendLabel, if (canStop) stopLabel else stringResource(Res.string.live),
                    onTap = if (canSend) ::send else null,
                    onHold = if (canStop) ::stop else startLive,
                    modifier = Modifier.testTag("message-send"),
                ) {
                    Box(Modifier.size(40.dp).background(
                        if (canSend) colors.containerColor else colors.disabledContainerColor, CircleShape,
                    ), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send, contentDescription = null,
                            tint = if (canSend) colors.contentColor else colors.disabledContentColor,
                        )
                    }
                    if (canStop) Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(8.dp)
                        .background(MaterialTheme.colorScheme.error, RoundedCornerShape(1.dp)))
                }
            } else {
                if (showStop) {
                    FilledIconButton(
                        onClick = ::stop,
                        enabled = canStop,
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                        modifier = Modifier.semantics { contentDescription = stopLabel },
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                    }
                }
                FilledIconButton(onClick = ::send, enabled = canSend, modifier = Modifier.testTag("message-send").semantics { contentDescription = sendLabel }) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                }
            }
        }
    }
}

@Composable
internal fun ComposerGestureButton(
    session: SessionKey,
    tapLabel: String,
    holdLabel: String,
    onTap: (() -> Unit)?,
    onHold: (() -> Unit)?,
    modifier: Modifier = Modifier,
    context: String? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val enabled = onTap != null || onHold != null
    Box(modifier.size(48.dp).semantics(mergeDescendants = true) {}.clearAndSetSemantics {
        role = Role.Button
        contentDescription = if (onTap == null && onHold != null) holdLabel else tapLabel
        if (!enabled) disabled()
        if (onTap != null) onClick(label = tapLabel) { onTap(); true }
        if (onHold != null) onLongClick(label = holdLabel) { onHold(); true }
        if (context != null) stateDescription = context
    }) {
        // Changing the session cancels an in-flight press.
        key(session) {
            Box(Modifier.fillMaxSize().clip(CircleShape).combinedClickable(
                enabled = enabled,
                role = Role.Button,
                // Always recognize a hold, even if it must produce no action.
                onLongClick = { onHold?.invoke() },
                hapticFeedbackEnabled = onHold != null,
                onClick = { onTap?.invoke() },
            ), contentAlignment = Alignment.Center, content = content)
        }
    }
}

@Composable
private fun ContextRing(fraction: Float, modifier: Modifier) {
    val pct = (fraction * 100).toInt()
    val color = when { pct >= 80 -> MaterialTheme.colorScheme.error; pct >= 50 -> warningColor(); else -> MaterialTheme.colorScheme.primary }
    CircularProgressIndicator(
        progress = { fraction },
        modifier = modifier,
        color = color,
        trackColor = MaterialTheme.colorScheme.outlineVariant,
        strokeWidth = 2.5.dp,
    )
}

@Composable
private fun MessageCursor(value: TextFieldValue, content: @Composable (Modifier, TextFieldColors) -> Unit) {
    val window = LocalDesktopWindow.current
    val colors = pillFieldColors()
    if (window == null || !LocalCursorBlinkEnabled.current) {
        content(Modifier, colors)
        return
    }
    var focused by remember { mutableStateOf(false) }
    val active = focused && window.isWindowFocused && value.selection.collapsed
    var visible by remember(active, value) { mutableStateOf(true) }
    if (active) LaunchedEffect(value) {
        repeat(10) {
            delay(500)
            visible = !visible
        }
    }
    // O cursor nativo continua acordando a janela mesmo com a cor transparente.
    CompositionLocalProvider(LocalCursorBlinkEnabled provides false) {
        content(Modifier.onFocusChanged { focused = it.isFocused }, if (visible) colors else colors.copy(cursorColor = Color.Transparent))
    }
}
