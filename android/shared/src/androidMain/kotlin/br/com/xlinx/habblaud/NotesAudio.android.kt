package br.com.xlinx.habblaud

import android.Manifest.permission.RECORD_AUDIO
import android.content.pm.PackageManager.PERMISSION_GRANTED
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal actual fun rememberNotesAudio(origin: String): NotesAudio? {
    val context = LocalContext.current.applicationContext
    return remember(context, origin) { NotesAudio(AndroidLiveAudio(context)) { context.liveVoice(origin, null) } }
}

@Composable
internal actual fun rememberNotesMicrophone(onGranted: () -> Unit, onDenied: () -> Unit): () -> Unit {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            if (granted) onGranted() else onDenied()
        }
    }
    return { if (context.checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) onGranted() else permission.launch(RECORD_AUDIO) }
}
