package br.com.xlinx.habblaud

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import br.com.xlinx.habblaud.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

// Mensagens de exceção podem conter URLs, cookies ou texto do usuário. Guarda só tipos e pontos de chamada.
internal fun androidDiagnostic(error: Throwable): String = buildString {
    for (cause in generateSequence(error) { it.cause }.take(6)) {
        appendLine(cause.javaClass.name)
        for (frame in cause.stackTrace.take(40)) {
            appendLine("  ${frame.className}.${frame.methodName}:${frame.lineNumber}")
        }
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var store: LocalStateStore
    private var crashDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installErrorReporting()
        initializeStorage(applicationContext)
        openFromNotification(intent)
        enableEdgeToEdge()
        store = LocalStateStore()
        lifecycleScope.launch {
            visibleSession.collect { key -> key?.let { NotificationService.cancelAlert(applicationContext, it) } }
        }
        setContent {
            val theme by store.theme.collectAsState(initial = "system")
            val dark = when (theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
            SideEffect {
                val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            var permissionResult by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                val result = permissionResult
                permissionResult = null
                val started = granted && NotificationService.start(applicationContext)
                result?.invoke(started)
            }
            fun changeNotifications(enabled: Boolean, result: ((Boolean) -> Unit)?) {
                val started = try {
                    when {
                        !enabled -> { NotificationService.stop(applicationContext); false }
                        NotificationService.allowed(applicationContext) -> NotificationService.start(applicationContext)
                        Build.VERSION.SDK_INT >= 33 &&
                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED -> {
                            permissionResult = result
                            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                            null
                        }
                        else -> false
                    }
                } catch (e: RuntimeException) {
                    permissionResult = null
                    Log.w(TAG, "Could not change notification delivery", e)
                    false
                }
                if (started != null) result?.invoke(started)
            }
            val notifications = NotificationPlatform(
                available = true,
                setEnabled = { changeNotifications(it, null) },
                openBackgroundSettings = { runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } },
                setEnabledFromSettings = { enabled, result -> changeNotifications(enabled, result) },
                restart = { NotificationService.start(applicationContext, restart = true) },
                deliverable = { NotificationService.allowed(applicationContext) },
            )
            CompositionLocalProvider(
                LocalNotificationPlatform provides notifications,
                LocalArtifactPreview provides androidArtifactPreview,
                LocalAppUpdateUi provides androidAppUpdateUi,
                LocalCompactSessionStatus provides true,
            ) {
                AndroidDownloadPermissions { AndroidMarkdownImages { ZaplaudApp(store) } }
            }
        }
        showPendingCrashReport()
    }
    override fun onDestroy() {
        crashDialog?.dismiss()
        crashDialog = null
        super.onDestroy()
    }
    private fun installErrorReporting() {
        if (!errorHandlerInstalled.compareAndSet(false, true)) return
        val appFilesDir = applicationContext.filesDir
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                File(appFilesDir, CRASH_REPORT_FILE).writeText(androidDiagnostic(error))
            } catch (_: Throwable) {
                // Melhor esforço: nunca mascarar a exceção original.
            } finally {
                previous?.uncaughtException(thread, error)
            }
        }
    }
    private fun showPendingCrashReport() {
        if (isFinishing || isDestroyed) return
        val file = File(filesDir, CRASH_REPORT_FILE)
        val report = runCatching { if (file.isFile) file.readText() else null }.getOrNull()?.takeIf(String::isNotBlank) ?: return
        runCatching {
            crashDialog = AlertDialog.Builder(this)
                .setTitle("O Zaplaud fechou com um erro")
                .setMessage("Na última execução o aplicativo encerrou inesperadamente. O diagnóstico contém só tipos de erro e pontos do código, sem mensagens nem dados da conversa.\n\n$report")
                .setCancelable(false)
                .setPositiveButton("Copiar") { _, _ ->
                    runCatching {
                        val clipboard = getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(ClipData.newPlainText("Zaplaud", report))
                    }
                    runCatching { file.delete() }
                    crashDialog = null
                }
                .setNegativeButton("Fechar") { _, _ ->
                    runCatching { file.delete() }
                    crashDialog = null
                }
                .show()
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); openFromNotification(intent) }
    override fun onStart() {
        super.onStart()
        visible.value = true
        checkAppUpdateOnStart()
        lifecycleScope.launch {
            try {
                NotificationService.startIfConfigured(applicationContext, store) { visible.value }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Could not read notification settings on start", e)
            }
        }
    }
    override fun onStop() { visible.value = false; super.onStop() }
    private fun openFromNotification(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_NOTIFICATION_LIST, false) == true) {
            pendingNotificationList.value = true
            pendingSession.value = null
            pendingNotificationPermission.value = null
            intent.removeExtra(EXTRA_NOTIFICATION_LIST)
        }
        intent?.getStringExtra(EXTRA_SESSION)?.let { value -> runCatching { SessionKey.deserialize(value) }.getOrNull()?.let {
            pendingNotificationList.value = false
            pendingNotificationPermission.value = intent.getStringExtra(EXTRA_NOTIFICATION_REQUEST)?.let { id -> it to id }
            pendingSession.value = it
        } }
        intent?.removeExtra(EXTRA_SESSION)
        intent?.removeExtra(EXTRA_NOTIFICATION_REQUEST)
    }
    companion object {
        private const val TAG = "MainActivity"
        private const val CRASH_REPORT_FILE = "ultimo-erro.txt"
        private val errorHandlerInstalled = AtomicBoolean(false)
        const val EXTRA_SESSION = "session"
        const val EXTRA_NOTIFICATION_LIST = "notification_list"
        const val EXTRA_NOTIFICATION_REQUEST = "notification_request"
        private val visible = MutableStateFlow(false)
        internal val visibleSession = combine(visible, notificationSession) { shown, key -> if (shown) key else null }
        internal fun isShowing(key: SessionKey) = suppressNotification(key, visible.value, notificationSession.value)
        /** Sessão tocada numa notificação, à espera de a lista carregar para abrir. */
        val pendingSession get() = br.com.xlinx.habblaud.pendingSession
    }
}
