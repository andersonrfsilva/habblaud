package br.com.xlinx.habblaud

import android.app.Notification
import android.app.NotificationManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import br.com.xlinx.habblaud.data.SessionKey
import android.content.Context
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.SessionCookieStore
import br.com.xlinx.habblaud.data.initializeStorage
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class HttpLoginInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = MockWebServer()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var notificationsEnabled = false
    private fun text(id: Int) = context.getString(id)
    private fun await(id: Int) = compose.waitUntil(15_000) { compose.onAllNodes(hasText(text(id))).fetchSemanticsNodes().isNotEmpty() }
    private fun click(id: Int) {
        if (id == R.string.cancel) {
            compose.onNodeWithTag("http-cancel", useUnmergedTree = true).performClick()
            return
        }
        if (id == R.string.login) compose.onNodeWithText(text(id)).performScrollTo()
        val nodes = compose.onAllNodes(hasText(text(id)))
        val index = nodes.fetchSemanticsNodes().indices.first { nodes[it].isDisplayed() }
        nodes[index].performClick()
    }
    private fun setField(id: Int, value: String) {
        compose.onNodeWithText(text(id)).performTextClearance()
        compose.onNodeWithText(text(id)).performTextInput(value)
    }
    private fun origin() = server.url("/").toString().removeSuffix("/")
    private fun savedOrigin() = compose.withFixture { LocalStateStore(context).servers().singleOrNull() }
    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.login)
    }
    private fun credentials() {
        setField(R.string.user, "teste")
        setField(R.string.password, "senha-ficticia")
        compose.hideIme(compose.onNodeWithText(text(R.string.password)))
    }
    private fun noRequest() {
        val until = android.os.SystemClock.uptimeMillis() + 300
        compose.waitUntil(5_000) {
            assertNull(server.takeRequest(0, TimeUnit.MILLISECONDS))
            android.os.SystemClock.uptimeMillis() >= until
        }
    }

    private fun awaitRequest(): RecordedRequest {
        var request: RecordedRequest? = null
        compose.waitUntil(5_000) {
            request = server.takeRequest(0, TimeUnit.MILLISECONDS)
            request != null
        }
        return requireNotNull(request)
    }
    private fun rejectedLogin() {
        server.enqueue(MockResponse().setResponseCode(401))
        click(R.string.confirm)
        val request = awaitRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/remote/login", request.path)
        await(R.string.login_error)
        assertEquals(1, server.requestCount)
    }

    @Before fun prepare() {
        runBlocking {
            val store = LocalStateStore(context)
            notificationsEnabled = store.notificationsEnabled()
            store.setNotificationsEnabled(false)
            store.clear()
        }
        context.stopService(android.content.Intent(context, NotificationService::class.java))
        context.filesDir.resolve("remote-session").delete()
        server.start()
    }

    @After fun cleanup() {
        scenario?.close()
        server.shutdown()
        compose.withFixture {
            val store = LocalStateStore(context)
            store.clear()
            store.setNotificationsEnabled(notificationsEnabled)
        }
        context.filesDir.resolve("remote-session").delete()
    }

    @Test fun httpRequiresConfirmationOnEveryAttempt() {
        launch()
        setField(R.string.server_url, origin())
        credentials()
        click(R.string.login)
        await(R.string.http_login_title)
        noRequest()
        assertNull(savedOrigin())
        click(R.string.cancel)
        noRequest()
        assertNull(savedOrigin())
        click(R.string.login)
        await(R.string.http_login_title)
        // O BACK testa o cancelamento do diálogo, não o fechamento do teclado.
        compose.hideIme(compose.onNodeWithText(text(R.string.http_login_title)))
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK"),
        ).use { it.readBytes() }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(text(R.string.http_login_title))).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText(text(R.string.http_login_title)).assertDoesNotExist()
        noRequest()
        assertNull(savedOrigin())
        click(R.string.login)
        await(R.string.http_login_title)
        rejectedLogin()
        credentials()
        click(R.string.login)
        await(R.string.http_login_title)
        assertEquals(1, server.requestCount)
    }

    @Test fun addingServerRequiresOnlyHttpConfirmationAndPreservesPrevious() {
        val previous = "http://127.0.0.1:1"
        runBlocking { LocalStateStore(context).addServer(previous) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.open_sessions)
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        compose.onNodeWithTag("add-server", useUnmergedTree = true).performClick()
        await(R.string.login)
        setField(R.string.server_url, origin())
        credentials()
        click(R.string.login)
        await(R.string.http_login_title)
        compose.onNodeWithText("Trocar servidor?").assertDoesNotExist()
        noRequest()
        assertEquals(previous, savedOrigin())
        click(R.string.cancel)
        noRequest()
        assertEquals(previous, savedOrigin())
        click(R.string.login)
        await(R.string.http_login_title)
        rejectedLogin()
        assertEquals(previous, savedOrigin())
    }

    @Test fun savedHttpOriginStillRequiresConfirmation() {
        runBlocking { LocalStateStore(context).addServer(origin()) }
        server.enqueue(MockResponse().setResponseCode(401))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val tag = "relogin:${origin()}"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag, useUnmergedTree = true).performClick()
        await(R.string.login)
        assertEquals("/api/access", awaitRequest().path)
        credentials()
        click(R.string.login)
        await(R.string.http_login_title)
        noRequest()
        assertEquals(origin(), savedOrigin())
    }

    @Test fun expiredSessionReloginRestoresList() {
        val origin = origin()
        val validCookie = "habblaud_remote=renewed"
        val staleCookie = "habblaud_remote=expired"
        val sessionTitle = "Conversa após novo login"
        initializeStorage(context)
        runBlocking { LocalStateStore(context).addServer(origin) }
        SessionCookieStore(origin).saveFromResponse("$origin/api/remote/login", listOf("$staleCookie; Path=/; HttpOnly"))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "POST" && request.path == "/api/remote/login") {
                    return MockResponse().setHeader("Set-Cookie", "$validCookie; Path=/; HttpOnly")
                        .setBody("""{"ok":true}""")
                }
                if (request.getHeader("Cookie") != validCookie) return MockResponse().setResponseCode(401)
                return when (request.path) {
                    "/api/access" -> MockResponse().setBody("""{"terminal":true}""")
                    "/api/sessions/recent" -> MockResponse().setBody("""{"sessions":[]}""")
                    "/api/cast" -> MockResponse().setBody("""{"members":[]}""")
                    "/api/stream?view=reader" -> MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("event: snapshot\ndata: " +
                            """{"agents":[{"id":"agent","kind":"main","account":"account","sessionId":"session","title":"$sessionTitle"}]}""" +
                            "\n\n")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val tag = "relogin:$origin"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val rejected = awaitRequest()
        assertEquals("/api/access", rejected.path)
        assertEquals(staleCookie, rejected.getHeader("Cookie"))
        compose.onNodeWithTag(tag, useUnmergedTree = true).performClick()
        await(R.string.login)
        credentials()
        click(R.string.login)
        await(R.string.http_login_title)
        click(R.string.confirm)

        await(R.string.open_sessions)
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(sessionTitle)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text(R.string.open_sessions)).assertIsDisplayed()
        compose.onNodeWithText(sessionTitle).assertIsDisplayed()
        compose.onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun liveFollowsOriginalSessionThroughLockAndNotificationControls() {
        // O teste apaga a tela e usa o microfone. Só executá-lo no emulador dedicado.
        org.junit.Assume.assumeTrue(Build.MODEL.contains("sdk_gphone") &&
            InstrumentationRegistry.getArguments().getString("liveCall") == "true")
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(command: String) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).use { it.readBytes() }
        }
        val notifications = context.getSystemService(NotificationManager::class.java)!!
        val audio = context.getSystemService(AudioManager::class.java)!!
        val power = context.getSystemService(PowerManager::class.java)!!
        fun note() = notifications.activeNotifications.firstOrNull { it.notification.channelId == "live_call" }?.notification
        fun action(label: String) = note()?.actions?.firstOrNull { it.title.toString() == label }?.actionIntent
        fun waitFor(label: String, predicate: () -> Boolean) {
            val end = android.os.SystemClock.elapsedRealtime() + 15_000
            while (!predicate()) {
                check(android.os.SystemClock.elapsedRealtime() < end) {
                    "$label: ${note()?.extras?.getString(Notification.EXTRA_TEXT)}"
                }
                android.os.SystemClock.sleep(80)
            }
        }
        fun key(id: String) = SessionKey(origin(), "omp", "account", id)
        initializeStorage(context)
        runBlocking {
            LocalStateStore(context).addServer(origin())
            LocalStateStore(context).setLastSession(key("one"))
        }
        SessionCookieStore(origin()).saveFromResponse("${origin()}/api/remote/login", listOf("habblaud_remote=fixture; Path=/; HttpOnly"))
        fun stream(event: String, json: String) = MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("event: $event\ndata: $json\n\n" + (": ping\n\n".repeat(4096)))
            .throttleBody(1024, 500, TimeUnit.MILLISECONDS)
        val agents = listOf("one", "two").joinToString(",") {
            """{"id":"$it","kind":"main","account":"account","provider":"omp","sessionId":"$it","title":"Sala $it","status":"idle","canMessage":true}"""
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().substringBefore('?')
                return when (path) {
                    "/api/access" -> MockResponse().setBody("""{"terminal":true,"messages":true,"messageSessionGuard":true}""")
                    "/api/sessions/recent" -> MockResponse().setBody("""{"sessions":[]}""")
                    "/api/cast" -> MockResponse().setBody("""{"members":[]}""")
                    "/api/stream" -> stream("snapshot", """{"agents":[$agents]}""")
                    "/api/agents/one/terminal", "/api/agents/two/terminal" -> {
                        val id = path.split('/')[3]
                        stream("init", """{"agentId":"$id","session":${key(id).serialize()},"entries":[]}""")
                    }
                    "/api/live/start" -> MockResponse().setBody("""{"ready":true}""")
                    "/api/live/listen" -> MockResponse().setBody("""{"text":""}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            compose.waitUntil(15_000) { compose.onNodeWithTag("message-send").isDisplayed() }
            compose.onNodeWithTag("message-send").performTouchInput { longClick() }
            waitFor("ouvindo") { action("Pausar") != null && audio.activeRecordingConfigurations.isNotEmpty() }
            compose.onNodeWithTag("message-input").assertDoesNotExist()
            pendingSession.value = key("two")
            compose.waitUntil(15_000) { compose.onNodeWithTag("message-input").isDisplayed() && notificationSession.value == key("two") }
            shell("input keyevent KEYCODE_HOME")
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("tela apagada") { !power.isInteractive && audio.activeRecordingConfigurations.isNotEmpty() }
            action("Pausar")!!.send()
            waitFor("pausada") { action("Retomar") != null && audio.activeRecordingConfigurations.isEmpty() }
            action("Retomar")!!.send()
            waitFor("retomada em segundo plano") { !power.isInteractive && audio.activeRecordingConfigurations.isNotEmpty() }
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            waitFor("tela ligada") { power.isInteractive }
            shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${context.packageName}/.MainActivity")
            compose.waitUntil(15_000) { notificationSession.value == key("two") && compose.onNodeWithTag("message-input").isDisplayed() }
            note()!!.contentIntent.send()
            compose.waitUntil(15_000) { notificationSession.value == key("one") && compose.onNodeWithText("Live · Ouvindo").isDisplayed() }
            action("Encerrar")!!.send()
            waitFor("encerrada") { note() == null && audio.activeRecordingConfigurations.isEmpty() }
            compose.waitUntil(10_000) { compose.onNodeWithTag("message-input").isDisplayed() }
        } finally {
            action("Encerrar")?.send()
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
    }

    @Test fun invalidUrlShowsExistingError() {
        launch()
        setField(R.string.server_url, "invalid")
        credentials()
        click(R.string.login)
        await(R.string.invalid_url)
        compose.onNodeWithText(text(R.string.http_login_title)).assertDoesNotExist()
        noRequest()
        assertNull(savedOrigin())
    }

    @Test fun recreationDoesNotRestorePasswordOrSendLogin() {
        launch()
        setField(R.string.server_url, origin())
        credentials()
        click(R.string.login)
        await(R.string.http_login_title)
        scenario!!.recreate()
        await(R.string.login)
        compose.onNodeWithText(text(R.string.http_login_title)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.login)).assertIsNotEnabled()
        noRequest()
        assertNull(savedOrigin())
    }

    @Test fun httpsStartsWithoutHttpWarning() {
        launch()
        setField(R.string.server_url, "https://127.0.0.1:1")
        credentials()
        click(R.string.login)
        await(R.string.network_error)
        compose.onNodeWithText(text(R.string.http_login_title)).assertDoesNotExist()
        noRequest()
    }
}
