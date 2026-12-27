package br.com.xlinx.habblaud

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.xlinx.habblaud.data.*
import br.com.xlinx.habblaud.resources.*
import org.jetbrains.compose.resources.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope

internal fun logoutError(cleaned: Boolean, revoked: Boolean): StringResource? = when {
    !cleaned -> Res.string.storage_error
    !revoked -> Res.string.logout_unconfirmed
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZaplaudApp(store: LocalStateStore = remember { LocalStateStore() }) {
    val notificationsPlatform = LocalNotificationPlatform.current
    val strings = rememberUiStrings() ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val theme by store.theme.collectAsState(initial = "system")
    val dark = when (theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    val fontScale by store.fontScale.collectAsState(initial = 1f)
    val density = LocalDensity.current
    val scaledDensity = remember(density, fontScale) { Density(density.density, density.fontScale * fontScale) }
    val uriHandler = LocalUriHandler.current
    val safeUriHandler = remember(uriHandler) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (isHttpMarkdownLink(uri)) uriHandler.openUri(uri)
            }
        }
    }
            MaterialTheme(colorScheme = if (dark) darkColorScheme(
                primary = Color(0xFF9CDCC6), onPrimary = Color(0xFF00382A),
                primaryContainer = Color(0xFF195342), onPrimaryContainer = Color(0xFFB8F5DD),
                secondary = Color(0xFFACD2C4), onSecondary = Color(0xFF17372D),
                secondaryContainer = Color(0xFF294D40), onSecondaryContainer = Color(0xFFC9EEE0),
                surface = Color(0xFF171F1B), onSurface = Color(0xFFE0E9E2),
                background = Color(0xFF101814), onBackground = Color(0xFFE0E9E2),
                surfaceVariant = Color(0xFF3E4A42), onSurfaceVariant = Color(0xFFC1CEC4),
                surfaceContainerLowest = Color(0xFF0B120F), surfaceContainerLow = Color(0xFF171F1B),
                surfaceContainer = Color(0xFF1B241F), surfaceContainerHigh = Color(0xFF253029),
                surfaceContainerHighest = Color(0xFF303B34)
            ) else lightColorScheme(
                primary = Color(0xFF176B58), onPrimary = Color.White,
                primaryContainer = Color(0xFFD3EEE3), onPrimaryContainer = Color(0xFF002117),
                secondary = Color(0xFF416A60), secondaryContainer = Color(0xFFDCEFE6), onSecondaryContainer = Color(0xFF173C31),
                surface = Color.White, background = Color(0xFFF7FAF8),
                surfaceVariant = Color(0xFFE2EEE7), onSurfaceVariant = Color(0xFF3C4A43),
                surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF3F8F4),
                surfaceContainer = Color(0xFFEBF3EE), surfaceContainerHigh = Color(0xFFE3EFE7),
                surfaceContainerHighest = Color(0xFFDBEAE1)
            )) {
                CompositionLocalProvider(LocalUriHandler provides safeUriHandler, LocalDensity provides scaledDensity) {
                var servers by remember { mutableStateOf<List<String>>(emptyList()) }
                val apis = remember { mutableStateMapOf<String, HabblaudApi>() }
                var needsLogin by remember { mutableStateOf<Set<String>>(emptySet()) }
                LaunchedEffect(needsLogin) {
                    needsLogin.forEach(downloadRegistry::drop)
                    LiveCall.current?.takeIf { it.item.key.origin in needsLogin }?.stop()
                }
                SideEffect {
                    downloadRegistry.unauthorized = { needsLogin = needsLogin + it }
                }
                var loaded by remember { mutableStateOf(false) }
                var showLogin by remember { mutableStateOf(false) }
                var loginOrigin by remember { mutableStateOf<String?>(null) }
                var confirmLogout by remember { mutableStateOf<String?>(null) }
                var busy by remember { mutableStateOf(false) }
                var message by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()
                var askNotifications by remember { mutableStateOf(false) }
                var savingNotificationChoice by remember { mutableStateOf(false) }
                LaunchedEffect(loaded, servers.isNotEmpty(), notificationsPlatform.available) {
                    if (!loaded || servers.isEmpty() || !notificationsPlatform.available) {
                        askNotifications = false
                        return@LaunchedEffect
                    }
                    try {
                        val preference = store.notificationPreference()
                        askNotifications = preference == null
                        // Desktop e iPad/Mac vigiam só com o app aberto: religa a cada abertura (o Android sobe o serviço no MainActivity e no boot).
                        if (preference == true && notificationsPlatform.whileOpenOnly) notificationsPlatform.setEnabled(true)
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        message = strings(Res.string.storage_error)
                    }
                }
                fun answerNotifications(enabled: Boolean) {
                    if (savingNotificationChoice) return
                    savingNotificationChoice = true
                    scope.launch {
                        try {
                            store.setNotificationsEnabled(enabled)
                            askNotifications = false
                            if (enabled) notificationsPlatform.setEnabled(true)
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            message = strings(Res.string.storage_error)
                        } finally { savingNotificationChoice = false }
                    }
                }
                suspend fun notificationsEnabled(): Boolean = try {
                    store.notificationsEnabled()
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (message.isEmpty()) message = strings(Res.string.storage_error)
                    false
                }
                LocalAppUpdateUi.current?.prompt?.invoke()
                DisposableEffect(Unit) {
                    onDispose { apis.values.forEach { it.close() } }
                }
                LaunchedEffect(Unit) {
                    try {
                        servers = store.servers()
                        for (origin in servers) {
                            val api = withContext(Dispatchers.IO) { HabblaudApi(origin) }
                            apis[origin] = api
                            if (api.cookies.requestHeader("$origin/api/access") == null) {
                                needsLogin = needsLogin + origin
                            }
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        message = strings(Res.string.storage_error)
                    } finally { loaded = true }
                    coroutineScope {
                        servers.forEach { origin ->
                            val api = apis[origin] ?: return@forEach
                            launch {
                                try {
                                    val generation = api.cookies.generation()
                                    api.access()
                                    // Uma consulta do leitor pode invalidar o cookie enquanto esta termina.
                                    if (apis[origin] === api && api.cookies.generation() == generation) {
                                        needsLogin = needsLogin - origin
                                    }
                                } catch (e: Exception) {
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                    if (e is ApiException && e.status == 401 && apis[origin] === api) {
                                        needsLogin = needsLogin + origin
                                    }
                                }
                            }
                        }
                    }
                }
                confirmLogout?.let { origin ->
                    AlertDialog(
                        onDismissRequest = { confirmLogout = null },
                        title = { Text(stringResource(Res.string.logout)) },
                        text = { Text(stringResource(Res.string.logout_server_warning, serverLabel(origin))) },
                        confirmButton = { TextButton(enabled = !busy, onClick = {
                            confirmLogout = null
                            LiveCall.current?.takeIf { it.item.key.origin == origin }?.stop()
                            busy = true
                            scope.launch {
                                try {
                                    withContext(NonCancellable) {
                                        val api = apis[origin]
                                        val revoked = try { api?.logout() ?: false } catch (_: Exception) { false }
                                        val cleaned = try { store.removeServer(origin); true } catch (_: Exception) { false }
                                        api?.close()
                                        apis.remove(origin)
                                        downloadRegistry.drop(origin)
                                        needsLogin = needsLogin - origin
                                        servers = servers - origin
                                        message = logoutError(cleaned, revoked)?.let { strings(it) }.orEmpty()
                                        if (servers.isNotEmpty() && notificationsEnabled()) notificationsPlatform.restart()
                                        else notificationsPlatform.setEnabled(false)
                                    }
                                } finally { busy = false }
                            }
                        }) { Text(stringResource(Res.string.confirm)) } },
                        dismissButton = { TextButton(onClick = { confirmLogout = null }) { Text(stringResource(Res.string.cancel)) } }
                    )
                }
                // No iOS, manter a tela na raiz preserva o foco e os toques no diálogo de HTTP.
                val onLoginDone: (String, HabblaudApi) -> Unit = { origin, api ->
                    apis.put(origin, api)?.close()
                    if (origin !in servers) servers = servers + origin
                    needsLogin = needsLogin - origin
                    showLogin = false
                    loginOrigin = null
                    message = ""
                    scope.launch {
                        if (notificationsEnabled()) notificationsPlatform.restart()
                    }
                }
                when {
                    !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) { CircularProgressIndicator() }
                    servers.isEmpty() -> key(loginOrigin) {
                        LoginForm(
                            initialUrl = loginOrigin.orEmpty(),
                            store = store,
                            onDone = onLoginDone,
                            onCancel = null
                        )
                    }
                    else -> Box(Modifier.fillMaxSize()) {
                        ReadingScreen(
                            downloadCenter = downloadRegistry::center,
                            apis = servers.mapNotNull { origin -> apis[origin]?.let { origin to it } }.toMap(),
                            needsLogin = needsLogin,
                            store = store,
                            onUnauthorized = { origin -> needsLogin = needsLogin + origin },
                            onLogin = { origin -> loginOrigin = origin; showLogin = true },
                            onLogout = { origin -> if (!busy) confirmLogout = origin }
                        )
                        if (showLogin) Surface(
                            Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            key(loginOrigin) {
                                LoginForm(
                                    initialUrl = loginOrigin.orEmpty(),
                                    store = store,
                                    onDone = onLoginDone,
                                    onCancel = {
                                        showLogin = false
                                        loginOrigin = null
                                    }
                                )
                            }
                        }
                    }
                }
                if (askNotifications && message.isEmpty()) AlertDialog(
                    onDismissRequest = { answerNotifications(false) },
                    title = { Text(stringResource(Res.string.notify_enable_prompt)) },
                    confirmButton = {
                        TextButton(enabled = !savingNotificationChoice, onClick = { answerNotifications(true) }) {
                            Text(stringResource(Res.string.notify_enable_yes))
                        }
                    },
                    dismissButton = {
                        TextButton(enabled = !savingNotificationChoice, onClick = { answerNotifications(false) }) {
                            Text(stringResource(Res.string.notify_enable_no))
                        }
                    },
                )
                if (message.isNotEmpty()) AlertDialog(
                    onDismissRequest = { message = "" },
                    text = { Text(message) },
                    confirmButton = { TextButton(onClick = { message = "" }) { Text(stringResource(Res.string.confirm)) } }
                )
                }
            }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginForm(
    initialUrl: String,
    store: LocalStateStore,
    onDone: (String, HabblaudApi) -> Unit,
    onCancel: (() -> Unit)?
) {
    val strings = rememberUiStrings() ?: return
    var url by remember { mutableStateOf(initialUrl) }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirmHttpOrigin by remember { mutableStateOf<String?>(null) }
    var retryUntil by remember { mutableLongStateOf(0L) }
    var pendingApi by remember { mutableStateOf<HabblaudApi?>(null) }
    val scope = rememberCoroutineScope()
    // O campo de texto do Compose no iPad não troca de campo com Tab do teclado físico.
    val focusManager = LocalFocusManager.current
    val tabMoves = Modifier.onPreviewKeyEvent {
        if (it.key != Key.Tab || it.isCtrlPressed || it.isAltPressed || it.isMetaPressed) false
        else {
            if (it.type == KeyEventType.KeyDown) focusManager.moveFocus(if (it.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
            true
        }
    }
    DisposableEffect(Unit) { onDispose { pendingApi?.close() } }
    fun connect() {
        val origin = UrlPolicy.origin(url)
        if (origin == null) { password = ""; message = strings(Res.string.invalid_url); return }
        val secret = password
        password = ""
        busy = true
        scope.launch {
            try {
                retryUntil = store.retryUntil(origin)
                if (uiNowMillis() < retryUntil) {
                    message = strings(Res.string.rate_limited, ((retryUntil - uiNowMillis() + 999) / 1000).toString())
                    return@launch
                }
                pendingApi?.close()
                pendingApi = null
                val current = withContext(Dispatchers.IO) { HabblaudApi(origin) }
                pendingApi = current
                current.login(user, secret)
                current.access()
                withContext(NonCancellable) {
                    store.addServer(origin)
                    onDone(origin, current)
                    pendingApi = null
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                message = when (e) {
                    is RedirectException -> strings(Res.string.redirect_error)
                    is ApiException -> when (e.status) {
                        401 -> strings(Res.string.login_error)
                        403 -> strings(Res.string.forbidden)
                        429 -> {
                            val now = uiNowMillis()
                            retryUntil = retryAfterDeadline(e.retryAfter, now)
                            store.setRetryUntil(origin, retryUntil)
                            strings(Res.string.rate_limited, e.retryAfter ?: "60")
                        }
                        else -> strings(Res.string.http_error, e.status)
                    }
                    is IllegalStateException -> strings(Res.string.storage_error)
                    else -> strings(Res.string.network_error)
                }
            } finally {
                pendingApi?.close()
                pendingApi = null
                busy = false
            }
        }
    }
    fun requestLogin() {
        val origin = UrlPolicy.origin(url)
        if (origin == null) connect()
        else if (origin.startsWith("http://")) confirmHttpOrigin = origin
        else connect()
    }
    confirmHttpOrigin?.let { origin ->
        AlertDialog(
            onDismissRequest = { confirmHttpOrigin = null },
            title = { Text(stringResource(Res.string.http_login_title)) },
            text = { Text(stringResource(Res.string.http_login_warning, origin)) },
            confirmButton = { TextButton(modifier = Modifier.testTag("http-confirm"), onClick = {
                confirmHttpOrigin = null
                if (UrlPolicy.origin(url) == origin) connect()
            }) { Text(stringResource(Res.string.confirm)) } },
            dismissButton = { TextButton(modifier = Modifier.testTag("http-cancel"), onClick = { confirmHttpOrigin = null }) { Text(stringResource(Res.string.cancel)) } }
        )
    }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(Res.string.app_name)) },
            navigationIcon = {
                if (onCancel != null) TextButton(enabled = !busy, onClick = onCancel) { Text(stringResource(Res.string.cancel)) }
            }
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(Res.string.connection), style = MaterialTheme.typography.headlineMedium)
            OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth().testTag("server-url").then(tabMoves), enabled = !busy, label = { Text(stringResource(Res.string.server_url)) }, singleLine = true)
            OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth().testTag("username").then(tabMoves), label = { Text(stringResource(Res.string.user)) }, singleLine = true)
            OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth().testTag("password").then(tabMoves), label = { Text(stringResource(Res.string.password)) }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
            Button(modifier = Modifier.fillMaxWidth().testTag("login-submit"), enabled = !busy && user.isNotEmpty() && password.isNotEmpty(), onClick = { requestLogin() }) { Text(stringResource(Res.string.login)) }
            if (busy) CircularProgressIndicator()
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        }
    }
}

/**
 * Tipografia do desktop (Linux e Mac): corpo em Light sem espaçamento extra, títulos em negrito.
 * O Linux passa a família que tem as duas faces; o Mac usa a fonte do sistema.
 */
fun desktopTypography(family: FontFamily = FontFamily.Default): Typography {
    val base = Typography()
    val light = FontWeight.Light
    val bold = FontWeight.Bold
    return base.copy(
        bodyLarge = base.bodyLarge.copy(fontFamily = family, fontWeight = light, letterSpacing = 0.sp),
        bodyMedium = base.bodyMedium.copy(fontFamily = family),
        bodySmall = base.bodySmall.copy(fontFamily = family),
        titleLarge = base.titleLarge.copy(fontFamily = family, fontWeight = bold),
        // A lista reserva o negrito para conversas não lidas.
        titleMedium = base.titleMedium.copy(fontFamily = family, fontWeight = light, letterSpacing = 0.5.sp),
        titleSmall = base.titleSmall.copy(fontFamily = family, fontWeight = bold),
        headlineMedium = base.headlineMedium.copy(fontFamily = family, fontWeight = bold),
        headlineSmall = base.headlineSmall.copy(fontFamily = family, fontWeight = bold),
        labelLarge = base.labelLarge.copy(fontFamily = family),
        labelMedium = base.labelMedium.copy(fontFamily = family),
        labelSmall = base.labelSmall.copy(fontFamily = family),
    )
}
