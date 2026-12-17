package br.com.xlinx.habblaud

import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.RECORD_AUDIO
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.snapshotFlow
import br.com.xlinx.habblaud.resources.*
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.getString

private const val CHANNEL = "live_call"
private const val NOTE = 2
private const val BLOCKED = "Permita as notificações e ative o canal Live para iniciar a ligação."
private const val FAILED = "Não foi possível iniciar o Live. Confira o microfone e se há outra ligação."

private fun Context.notificationsAllowed(): Boolean {
    val manager = checkNotNull(getSystemService(NotificationManager::class.java))
    return (Build.VERSION.SDK_INT < 33 || checkSelfPermission(POST_NOTIFICATIONS) == PERMISSION_GRANTED) &&
        manager.areNotificationsEnabled() &&
        (manager.getNotificationChannel(CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_NONE) > NotificationManager.IMPORTANCE_NONE
}

// Idempotent; startForeground with a missing channel crashes the app ("Bad notification for startForeground").
private fun Context.createLiveChannel() = checkNotNull(getSystemService(NotificationManager::class.java))
    .createNotificationChannel(NotificationChannel(CHANNEL, "Live", NotificationManager.IMPORTANCE_LOW).apply {
        setShowBadge(false)
        setSound(null, null)
    })

private fun LiveCall.canSkip() = phase == Res.string.live_preparing || phase == Res.string.live_speaking

class LiveCallService : Service() {
    companion object {
        // Only retain the UI callback until Android accepts or rejects foreground ownership.
        private var pending: Pair<String, (String) -> Unit>? = null

        internal fun start(context: Context, onReady: () -> LiveCall?, onError: (String) -> Unit) {
            try {
                context.createLiveChannel()
                if (!context.notificationsAllowed()) return onError(BLOCKED)
            } catch (_: RuntimeException) {
                return onError(BLOCKED)
            }
            val call = onReady() ?: return
            pending = call.id to onError
            try {
                checkNotNull(context.startForegroundService(Intent(context, LiveCallService::class.java)
                    .setAction("start").putExtra("call", call.id)))
            } catch (_: RuntimeException) {
                pending = null
                call.stop()
                onError(FAILED)
            }
        }
    }

    private val scope = MainScope()
    private var owner: LiveCall? = null
    private val notificationChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!notificationsAllowed()) owner?.stop()
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val call = LiveCall.current
        val id = intent?.getStringExtra("call")
        val request = pending?.takeIf { it.first == id && intent?.action == "start" }
        if (request != null && call?.id != id) pending = null
        if (call != null && call.id == id) {
            when {
                owner === call -> when (intent?.action) {
                    "pause" -> if (!call.paused) call.togglePause()
                    "resume" -> if (call.paused) call.togglePause()
                    "skip" -> if (call.canSkip()) call.skip()
                    "stop" -> call.stop()
                }
                request != null && owner == null -> {
                    owner = call
                    scope.launch(Dispatchers.Main.immediate) { serve(call) }
                }
            }
        }
        if (owner == null) {
            if (intent?.action == "start") {
                enterForeground(startingNotification())
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    // Android requires startForeground before any stop after startForegroundService; microphone type needs RECORD_AUDIO on 34+.
    private fun enterForeground(notification: Notification): Boolean = try {
        createLiveChannel()
        if (Build.VERSION.SDK_INT >= 29) {
            val mic = if (checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            startForeground(NOTE, notification, mic or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTE, notification)
        }
        true
    } catch (_: RuntimeException) {
        false
    }

    private fun startingNotification(): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setContentTitle(applicationInfo.loadLabel(packageManager))
        .setContentText("Live · Iniciando…")
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
        .build()

    private suspend fun serve(call: LiveCall) {
        val manager = checkNotNull(getSystemService(AudioManager::class.java))
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                if (change < 0 && owner === call) call.stop()
            }.build()
        var wake: PowerManager.WakeLock? = null
        var watching = false
        var focused = false
        try {
            if (!enterForeground(notification(call, "Live · Iniciando…"))) {
                pending?.takeIf { it.first == call.id }?.second?.invoke(FAILED)
                return
            }
            if (!notificationsAllowed()) {
                pending?.second?.invoke(BLOCKED)
                return
            }
            check(checkSelfPermission(RECORD_AUDIO) == PERMISSION_GRANTED)
            focused = manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            check(focused && manager.mode == AudioManager.MODE_NORMAL)
            wake = checkNotNull(getSystemService(PowerManager::class.java))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:Live")
            wake.acquire()
            if (Build.VERSION.SDK_INT >= 28) {
                registerReceiver(notificationChanges, IntentFilter(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED).apply {
                    addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
                })
                watching = true
            }
            pending = null
            coroutineScope {
                val updates = launch {
                    val notes = checkNotNull(getSystemService(NotificationManager::class.java))
                    snapshotFlow { if (LiveCall.current === call) call.phase to call.paused else null }.collect { state ->
                        if (state == null || !notificationsAllowed()) {
                            call.stop()
                            return@collect
                        }
                        val text = getString(state.first)
                        if (LiveCall.current === call) notes.notify(NOTE, notification(call, text))
                    }
                }
                try {
                    call.run(AndroidLiveAudio(this@LiveCallService))
                } finally {
                    updates.cancel()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            pending?.takeIf { it.first == call.id }?.second?.invoke(FAILED)
        } finally {
            if (pending?.first == call.id) pending = null
            call.stop()
            if (wake?.isHeld == true) wake.release()
            if (watching) unregisterReceiver(notificationChanges)
            if (focused) manager.abandonAudioFocusRequest(focus)
            owner = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun notification(call: LiveCall, text: String): Notification {
        val uri = Uri.Builder().scheme("zaplaud").authority("live").appendPath(call.id).build()
        val open = checkNotNull(packageManager.getLaunchIntentForPackage(packageName))
            .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .setData(uri).putExtra("session", call.item.key.serialize())
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setContentText(text)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        fun action(command: String, label: String) {
            val intent = Intent(this, LiveCallService::class.java).setAction(command).setData(uri).putExtra("call", call.id)
            val pendingIntent = PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            val icon = Icon.createWithResource(this, when (command) {
                "pause" -> android.R.drawable.ic_media_pause
                "resume" -> android.R.drawable.ic_media_play
                "skip" -> android.R.drawable.ic_media_next
                else -> android.R.drawable.ic_menu_close_clear_cancel
            })
            builder.addAction(Notification.Action.Builder(icon, label, pendingIntent).build())
        }
        if (call.paused) action("resume", "Retomar") else action("pause", "Pausar")
        if (call.canSkip()) action("skip", "Pular")
        action("stop", "Encerrar")
        return builder.build()
    }

    override fun onDestroy() {
        owner?.stop()
        scope.cancel()
        super.onDestroy()
    }
}
