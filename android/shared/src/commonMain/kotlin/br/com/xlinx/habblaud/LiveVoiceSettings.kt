package br.com.xlinx.habblaud

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.objects
import br.com.xlinx.habblaud.data.string
import br.com.xlinx.habblaud.data.wireJson
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.jsonObject
import kotlin.math.roundToInt

private val liveVoices = mapOf("pf_dora" to "Dora", "pm_alex" to "Alex", "pm_santa" to "Santa", "piper_faber" to "Faber (Piper)")

@Composable
internal fun LiveVoiceSettingsContent(
    api: HabblaudApi,
    globalVoice: () -> Pair<String, Float>,
    castVoice: (String) -> String?,
    silenceSeconds: () -> Int,
    play: suspend (ByteArray) -> Unit,
    save: (cast: String?, voice: String?, speed: Float, silence: Int) -> Boolean,
) {
    var members by remember(api) { mutableStateOf<Map<String, String>?>(null) }
    var targetsOpen by remember(api) { mutableStateOf(false) }
    var castError by remember(api) { mutableStateOf(false) }
    var castId by remember(api) { mutableStateOf<String?>(null) }
    LaunchedEffect(api, targetsOpen) {
        if (!targetsOpen || members != null) return@LaunchedEffect
        castError = false
        try {
            val cast = wireJson.parseToJsonElement(api.request("/api/cast")).jsonObject.objects("members")
            members = buildMap {
                for (member in cast) {
                    val id = member.string("id")?.takeIf { it.isNotBlank() } ?: continue
                    put(id, member.string("name")?.takeIf { it.isNotBlank() } ?: id)
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            castError = true
        }
    }

    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Voz do Zaplaud Live", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary)
        Box {
            OutlinedButton(onClick = { targetsOpen = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Configurar: ${castId?.let { members?.get(it) } ?: "Padrão global"}")
            }
            DropdownMenu(expanded = targetsOpen, onDismissRequest = { targetsOpen = false }, modifier = Modifier.heightIn(max = MENU_MAX_HEIGHT)) {
                DropdownMenuItem(text = { Text("Padrão global") }, onClick = { castId = null; targetsOpen = false })
                members?.forEach { (id, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = { castId = id; targetsOpen = false })
                }
                if (members.isNullOrEmpty()) {
                    val message = when {
                        castError -> "Erro ao carregar personagens. Reabra para tentar de novo."
                        members == null -> "Carregando personagens…"
                        else -> "Nenhum personagem disponível."
                    }
                    Text(message, Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        }
        key(api, castId) {
            val (defaultVoice, initialSpeed) = remember { globalVoice() }
            var voice by remember {
                val target = castId
                mutableStateOf(if (target == null) defaultVoice else castVoice(target)?.takeIf { it in liveVoices })
            }
            var speed by remember { mutableFloatStateOf(initialSpeed) }
            var silence by remember { mutableIntStateOf(silenceSeconds()) }
            var voicesOpen by remember { mutableStateOf(false) }
            var preview by remember { mutableStateOf(false) }
            var status by remember { mutableStateOf("") }
            val inCall = LiveCall.current != null
            LaunchedEffect(preview, inCall) {
                if (!preview) return@LaunchedEffect
                if (inCall) {
                    preview = false
                    status = ""
                    return@LaunchedEffect
                }
                try {
                    status = "Gerando prévia…"
                    val pcm = api.liveSpeak("Olá! Esta é a minha voz no Zaplaud Live.", voice ?: defaultVoice, speed)
                    if (LiveCall.current == null) {
                        status = "Reproduzindo prévia…"
                        play(pcm)
                    }
                    status = ""
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    status = "Não foi possível ouvir a prévia. Tente novamente."
                }
                preview = false
            }
            val inherited = "Usar padrão (${liveVoices[defaultVoice]})"
            Box {
                OutlinedButton(onClick = { voicesOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Voz: ${voice?.let { liveVoices[it] } ?: inherited}")
                }
                DropdownMenu(expanded = voicesOpen, onDismissRequest = { voicesOpen = false }, modifier = Modifier.heightIn(max = MENU_MAX_HEIGHT)) {
                    fun select(id: String?) {
                        preview = false
                        status = ""
                        voicesOpen = false
                        voice = id
                    }
                    if (castId != null) DropdownMenuItem(text = { Text(inherited) }, onClick = { select(null) })
                    liveVoices.forEach { (id, name) ->
                        DropdownMenuItem(text = { Text(name) }, onClick = { select(id) })
                    }
                }
            }
            val rate = (speed * 100).roundToInt().let { "${it / 100},${(it % 100).toString().padStart(2, '0')}×" }
            Text("Velocidade global: $rate", style = MaterialTheme.typography.bodyMedium)
            Slider(value = speed, onValueChange = {
                preview = false
                status = ""
                speed = it
            }, valueRange = 0.75f..1.5f, steps = 14, modifier = Modifier.semantics {
                contentDescription = "Velocidade global"
                stateDescription = rate
            })
            Text("Silêncio antes de enviar: $silence s", style = MaterialTheme.typography.bodyMedium)
            Slider(value = silence.toFloat(), onValueChange = {
                silence = it.toInt()
                status = ""
            }, valueRange = 1f..5f, steps = 3, modifier = Modifier.semantics {
                contentDescription = "Silêncio antes de enviar"
                stateDescription = if (silence == 1) "1 segundo" else "$silence segundos"
            })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(modifier = Modifier.weight(1.4f), enabled = !inCall, onClick = {
                    status = ""
                    preview = !preview
                }) { Text(if (preview) "Parar prévia" else "Ouvir prévia") }
                Button(modifier = Modifier.weight(1f), enabled = !preview, onClick = {
                    status = if (save(castId, voice, speed, silence)) "Preferências salvas."
                        else "Não foi possível salvar as preferências. Tente novamente."
                }) { Text("Salvar") }
            }
            if (inCall) Text("Prévia indisponível durante a ligação.", style = MaterialTheme.typography.bodySmall)
            if (status.isNotEmpty()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
