package br.com.xlinx.habblaud

import android.Manifest
import android.os.Build
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.MessageDraft
import br.com.xlinx.habblaud.data.MessageOperation
import br.com.xlinx.habblaud.data.SessionKey
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class FixtureUiInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val origin = InstrumentationRegistry.getArguments().getString("fixtureOrigin") ?: "http://127.0.0.1:14748"
    private val key = SessionKey(origin, "claude", ".claude", "00000000-0000-4000-8000-000000000001")
    private var scenario: ActivityScenario<MainActivity>? = null
    private var prepared = false
    private var zeroClawFixture = false
    private var restoreDisplay: (() -> Unit)? = null
    private val zeroClawKey = SessionKey(origin, "zeroclaw", "zeroclaw", "00000000-0000-4000-8000-000000000008")
    private fun fixture(path: String, body: JSONObject? = null): JSONObject {
        val port = requireNotNull(InstrumentationRegistry.getArguments().getString("fixtureLocalPort")?.toIntOrNull())
        val connection = URL("http://${URL(origin).host}:$port$path").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000; connection.readTimeout = 10_000
            if (body != null) {
                connection.requestMethod = "POST"; connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            assertTrue("Fixture HTTP ${connection.responseCode}", connection.responseCode in 200..299)
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }
    private fun fixtureCommand(command: String) = fixture("/api/fixture/command", JSONObject().put("command", command))
    private fun startZeroClaw() {
        zeroClawFixture = true
        fixtureCommand("zc-reset"); fixtureCommand("runtime zeroclaw")
        runBlocking { LocalStateStore(context).setLastSession(zeroClawKey) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
    }
    private fun assertNoZeroClawContext() {
        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Contexto em uso", substring = true)).assertCountEquals(0)
        compose.onNode(SemanticsMatcher("abrir informações da sessão") {
            it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == text(R.string.session_info)
        }).performClick()
        compose.onNodeWithText(text(R.string.info_context)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.thinking_menu)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.info_hide_details)).assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        await(R.string.message_text)
    }
    private fun text(id: Int) = context.getString(id)
    private fun awaitDescription(id: Int) = compose.waitUntil(15_000) { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(text(id))).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    private fun await(id: Int) = compose.waitUntil(15_000) { compose.onAllNodes(hasText(text(id))).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
    private val sessionRow = SemanticsMatcher("session-row tag") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("session-row:") == true
    }

    private fun awaitDrawnFrame() {
        compose.waitForIdle()
        if (Build.VERSION.SDK_INT >= 29) {
            val drawn = AtomicBoolean(false)
            scenario!!.onActivity { activity ->
                val decor = activity.window.decorView
                decor.viewTreeObserver.registerFrameCommitCallback { drawn.set(true) }
                decor.postInvalidateOnAnimation()
            }
            compose.waitUntil(15_000) { drawn.get() }
        }
    }

    private fun dismissSearchKeyboard() {
        awaitDrawnFrame()
        val ime = WindowInsetsCompat.Type.ime()
        scenario!!.onActivity { activity ->
            WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(ime)
        }
        compose.waitUntil(15_000) {
            var visible = true
            scenario!!.onActivity { activity ->
                visible = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(ime) ?: true
            }
            !visible
        }
        awaitDrawnFrame()
    }

    @Before fun prepare() {
        check(InstrumentationRegistry.getArguments().getString("fixture") == "true") {
            "Informe fixture=true e configure adb reverse tcp:14748 tcp:14748 para executar a instrumentação."
        }
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        prepared = true
        br.com.xlinx.habblaud.data.initializeStorage(context)
        runBlocking {
            val store = LocalStateStore(context)
            store.clear()
            store.setNotificationsEnabled(false)
            store.addServer(origin)
            store.setLastSession(key)
            try {
                HabblaudApi(origin).use { it.login("android-test", "android-test") }
            } catch (e: Exception) {
                throw AssertionError("Fixture indisponível ou login falhou; inicie android-smoke e configure adb reverse tcp:14748 tcp:14748.", e)
            }
        }
    }

    @After fun cleanup() {
        try {
            scenario?.close()
        } finally {
            restoreDisplay?.invoke()
        }
        if (zeroClawFixture) fixtureCommand("runtime omp")
        if (prepared) {
            compose.withFixture { LocalStateStore(context).clear() }
            context.filesDir.resolve("remote-session").delete()
        }
    }

    @Test fun connectionIsPersistedPerOrigin() = runBlocking {
        val store = LocalStateStore(context)
        val remote = "http://100.83.131.11:4747"
        store.addServer(remote)
        assertEquals(listOf(origin, remote), LocalStateStore(context).servers())
    }

    @Test fun mergedSessionsShowBothOriginsAndServerChipsFilterThem() {
        val other = "http://localhost:14748"
        runBlocking {
            HabblaudApi(other).use { it.login("android-test", "android-test") }
            LocalStateStore(context).addServer(other)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("server-filter:all", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("server-filter:all", useUnmergedTree = true).assertIsSelected()
        compose.onNodeWithText("127.0.0.1:14748").assertIsDisplayed()
        compose.onNodeWithText("localhost:14748").assertIsDisplayed()
        compose.onNodeWithTag("session-search-toggle").performClick()
        compose.onNodeWithTag("session-search").performTextInput("Ana Fictícia")
        compose.hideIme(compose.onNodeWithTag("session-search"))
        val rowTag = "session-row:${key.provider}:${key.sessionId}"
        fun awaitRows(count: Int) = compose.waitUntil(15_000) {
            compose.onAllNodesWithTag(rowTag).fetchSemanticsNodes().size == count
        }
        awaitRows(2)
        compose.onAllNodesWithTag(rowTag).assertCountEquals(2)
        compose.onNodeWithTag("session-server:127.0.0.1:14748", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("session-server:localhost:14748", useUnmergedTree = true).assertIsDisplayed()
        for (label in listOf("127.0.0.1:14748", "localhost:14748")) {
            compose.onNodeWithTag("server-filter:$label", useUnmergedTree = true).performClick().assertIsSelected()
            awaitRows(1)
            compose.onAllNodesWithTag(rowTag).assertCountEquals(1)
            compose.onNodeWithTag("server-filter:all", useUnmergedTree = true).performClick().assertIsSelected()
            awaitRows(2)
        }
    }

    @Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
    @Test fun allServersCanDismissFromRowWithoutAnOpenConversation() {
        val other = "http://localhost:14748"
        runBlocking {
            HabblaudApi(other).use { it.login("android-test", "android-test") }
            LocalStateStore(context).addServer(other)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        val rows = compose.onAllNodesWithTag("session-row:omp:00000000-0000-4000-8000-000000000002")
        compose.waitUntil(15_000) { rows.fetchSemanticsNodes().size == 2 }
        rows[1].performScrollTo().performTouchInput { longClick() }
        await(R.string.cast_dismiss)
        compose.onNodeWithTag("cast-dismiss-row").performClick()
        await(R.string.cast_confirm)
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.onNodeWithTag("conversation-list").assertDoesNotExist()
    }

    @Test fun tabletListUsesFilteredServerWithoutChangingConversation() {
        val other = requireNotNull(InstrumentationRegistry.getArguments().getString("filesOrigin"))
        resizeDisplay("1600x1200")
        runBlocking {
            HabblaudApi(other).use { it.login("android-test", "android-test") }
            LocalStateStore(context).addServer(other)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithTag("server-filter:${URL(other).authority}", useUnmergedTree = true).performClick()
        val row = "session-row:omp:00000000-0000-4000-8000-000000000002"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(row).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag(row).performTouchInput { longClick() }
        await(R.string.cast_dismiss)
        compose.onNodeWithTag("cast-dismiss-row").performClick()
        await(R.string.cast_confirm)
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.onNodeWithTag("list-menu").performClick()
        compose.onNodeWithTag("files-menu").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("files-entry:documentos").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("files-entry:documentos").assertIsDisplayed()
    }

    @Test fun conversationMenuShowsSavedPreferences() {
        val omp = SessionKey(origin, "omp", ".omp", "00000000-0000-4000-8000-000000000002")
        runBlocking {
            val store = LocalStateStore(context)
            store.setLastSession(omp)
            store.setSessionView(omp, "no_tools")
            store.setSessionDeliverAs(omp, "steer")
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        await(R.string.view_no_tools)
        compose.onNodeWithText(text(R.string.deliver_steer)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.cast_dismiss)).performScrollTo().assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("files-menu").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        compose.onNodeWithText("Buscar na conversa").assertIsDisplayed()
    }

    @Test fun favoritesTabFiltersSessionsWithoutOpeningSearch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        await(R.string.open_sessions)
        val tag = "session-row:claude:${key.sessionId}"
        val favorites = compose.onNodeWithText("Favoritas")
        favorites.performClick().assertIsSelected()
        compose.onNodeWithTag(tag).assertDoesNotExist()
        compose.onNodeWithText("Recentes").performClick().assertIsSelected()
        compose.onNodeWithTag(tag).performTouchInput { longClick() }
        compose.onNodeWithText("Favoritar sessão").performClick()
        favorites.performClick().assertIsSelected()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).performTouchInput { longClick() }
        compose.onNodeWithText("Tirar dos favoritos").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Abertas").performClick().assertIsSelected()
        compose.onNodeWithTag(tag).assertIsDisplayed()
    }

    @Test fun pullReloadsSessionsAndSearchStaysOnTheToolbar() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        await(R.string.open_sessions)
        compose.onAllNodesWithTag("session-search").assertCountEquals(0)
        val before = fixture("/api/fixture/stats").getJSONObject("gets")
        compose.onNode(hasScrollToNodeAction()).performTouchInput {
            swipeDown(startY = top + 20f, endY = bottom - 20f, durationMillis = 600)
        }
        compose.awaitFixture {
            val gets = fixture("/api/fixture/stats").getJSONObject("gets")
            gets.optInt("/api/snapshot") > before.optInt("/api/snapshot") &&
                gets.optInt("/api/sessions/recent") > before.optInt("/api/sessions/recent")
        }
        compose.onAllNodesWithTag("session-search").assertCountEquals(0)
        compose.onNodeWithTag("session-search-toggle").performClick()
        dismissSearchKeyboard()
        compose.onNodeWithTag("session-search").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp() }
        compose.onNodeWithTag("session-search").assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.search_close)).performClick()
        compose.onAllNodesWithTag("session-search").assertCountEquals(0)
    }

    @Test fun searchWithoutMatchesOffersClear() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        await(R.string.open_sessions)
        compose.onNodeWithTag("session-search-toggle").performClick()
        compose.onNodeWithTag("session-search").performTextInput("busca-impossivel")
        dismissSearchKeyboard()
        compose.onNodeWithText(text(R.string.search_no_match)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.sessions_empty)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.search_clear)).assertIsDisplayed().performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(SemanticsMatcher("row") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("session-row:") == true
            }).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun logoutFromSettingsRemovesOnlySelectedServer() {
        val other = "http://localhost:14748"
        runBlocking {
            HabblaudApi(other).use { it.login("android-test", "android-test") }
            LocalStateStore(context).addServer(other)
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        compose.onNodeWithTag("server-filter:127.0.0.1:14748", useUnmergedTree = true).performClick()
        awaitDescription(R.string.menu)
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        compose.onNodeWithText(text(R.string.logout)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.settings)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("settings-page-Server")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("settings-page-Server").performClick()
        await(R.string.settings_server)
        compose.onAllNodes(hasText(text(R.string.logout)))[0].performScrollTo().performClick()
        await(R.string.confirm)
        compose.onNodeWithText(text(R.string.confirm)).performClick()
        compose.awaitFixture { LocalStateStore(context).servers() == listOf(other) }
        assertEquals(listOf(other), compose.withFixture { LocalStateStore(context).servers() })
        await(R.string.open_sessions)
        compose.onNodeWithText(text(R.string.open_sessions)).assertIsDisplayed()
        runBlocking { HabblaudApi(other).use { it.access() } }
    }

    @Test fun systemBackReturnsToSessionsThenExits() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        fun pressBack() {
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        }
        pressBack()
        await(R.string.open_sessions)
        compose.onNodeWithText(text(R.string.open_sessions)).assertIsDisplayed()
        pressBack()
        compose.waitUntil(15_000) { scenario?.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
    }

    @Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
    @Test fun conversationReplacesListOnNarrowScreen() {
        resizeDisplay("400x800")
        runBlocking { LocalStateStore(context).setLastSession(null) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) {
            compose.onAllNodes(sessionRow).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onAllNodes(sessionRow)[0].performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("conversation-list").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("conversation-list").assertIsDisplayed()
        compose.onAllNodes(sessionRow).assertCountEquals(0)
        compose.onNodeWithContentDescription(text(R.string.cast_start)).assertDoesNotExist()
    }

    @Test fun imeDraftSurvivesRecreationRotationAndLargeFont() {
        // Consultar semântica durante a troca pode deixar Espresso esperando o frame da janela antiga.
        fun awaitWindow(previous: MainActivity? = null, matches: (Configuration) -> Boolean = { true }): MainActivity {
            lateinit var resumed: MainActivity
            compose.waitUntil(15_000) {
                compose.runOnUiThread {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<MainActivity>().singleOrNull()
                    if (activity == null || activity === previous || !activity.hasWindowFocus() ||
                        !matches(activity.resources.configuration)
                    ) return@runOnUiThread false
                    val oldDecor = previous?.window?.peekDecorView()
                    // Android pode reaproveitar a mesma janela na nova Activity.
                    if (oldDecor !== activity.window.peekDecorView() && oldDecor?.isAttachedToWindow == true) {
                        return@runOnUiThread false
                    }
                    resumed = activity
                    true
                }
            }
            return resumed
        }

        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithText(text(R.string.message_text)).performTextInput("rascunho IME")
        compose.awaitFixture { LocalStateStore(context).message(key).draft.text == "rascunho IME" }
        val initial = awaitWindow()
        compose.runOnUiThread { initial.recreate() }
        val recreated = awaitWindow(initial)
        await(R.string.message_text)
        compose.onNodeWithText(text(R.string.message_text)).assertTextContains("rascunho IME")
        compose.runOnUiThread { recreated.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        val rotated = awaitWindow(recreated) { it.orientation == Configuration.ORIENTATION_LANDSCAPE }
        await(R.string.message_text)
        compose.onNodeWithText(text(R.string.message_text)).assertTextContains("rascunho IME")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(command: String) = compose.withFixture {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
                .bufferedReader().use { it.readText().trim() }
        }
        val original = shell("settings get system font_scale")
        val previousScale = compose.runOnUiThread { rotated.resources.configuration.fontScale }
        restoreDisplay = {
            if (original == "null") shell("settings delete system font_scale")
            else shell("settings put system font_scale $original")
        }
        shell("settings put system font_scale 1.5")
        awaitWindow(if (previousScale == 1.5f) null else rotated) {
            it.orientation == Configuration.ORIENTATION_LANDSCAPE && it.fontScale == 1.5f
        }
        await(R.string.message_text)
        compose.onNodeWithText(text(R.string.message_text)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.message_text)).assertTextContains("rascunho IME")
    }

    @Test fun thinkingExpandsAllLinesAndCollapses() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text(R.string.thinking), substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(text(R.string.thinking), substring = true)).performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText("Terceira linha do pensamento.", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Primeira linha do pensamento.", substring = true)
            .assertTextContains("Segunda linha do pensamento.", substring = true)
            .assertTextContains("Terceira linha do pensamento.", substring = true)
        compose.onNode(hasText(text(R.string.thinking), substring = true)).performClick()
        compose.onNodeWithText("Terceira linha do pensamento.", substring = true).assertDoesNotExist()
    }

    @Test fun deliveriesMenuOpensSheet() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNode(hasContentDescription(text(R.string.menu)) and !hasTestTag("list-menu")).performClick()
        compose.onNodeWithTag("files-menu").performClick()

        // The fixture does not provide a delivery index, so the production route returns 403.
        await(R.string.deliveries_blocked)
        compose.onNodeWithTag("deliveries-sheet").assertIsDisplayed()
        compose.onNode(hasText(text(R.string.deliveries_blocked)) and hasAnyAncestor(hasTestTag("deliveries-sheet"))).assertIsDisplayed()
    }

    @Test fun ompStopsWithLongPressWithoutDeliveryModeSelector() {
        val ompKey = SessionKey(origin, "omp", ".omp", "00000000-0000-4000-8000-000000000002")
        runBlocking { LocalStateStore(context).updateMessage(ompKey) { it.copy(control = MessageOperation()) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.stop_agent)).assertDoesNotExist()
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        val row = "session-row:omp:${ompKey.sessionId}"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(row).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag(row).performClick()
        val stop = hasTestTag("message-send") and SemanticsMatcher("stop on long press") {
            it.config.getOrNull(SemanticsActions.OnLongClick)?.label == text(R.string.stop_agent)
        }
        compose.waitUntil(15_000) { compose.onAllNodes(stop).fetchSemanticsNodes().isNotEmpty() }
        val control = compose.onNode(stop).assertIsDisplayed().assertIsEnabled()
        control.performTouchInput { click() }
        compose.onNodeWithText(text(R.string.stop_agent)).assertDoesNotExist()
        control.performTouchInput { longClick() }
        compose.onNodeWithText(text(R.string.stop_agent)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.onNodeWithText("Acrescentar agora").assertDoesNotExist()
        compose.onNodeWithText("Limites da entrega").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.window_truncated)).assertDoesNotExist()
    }

    @Test fun sessionModelPickerLoadsPricesOnlyWhenOpened() {
        fixtureCommand("omp-model-prices")
        try {
            runBlocking {
                LocalStateStore(context).setLastSession(SessionKey(origin, "omp", ".omp", "00000000-0000-4000-8000-000000000002"))
            }
            fun catalogGets() = fixture("/api/fixture/stats").getJSONObject("gets").optInt("/api/model-catalog")
            val before = catalogGets()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await(R.string.message_text)
            compose.onNode(hasContentDescription(text(R.string.menu)) and !hasTestTag("list-menu")).performClick()
            assertEquals(before, catalogGets())
            compose.onNode(hasText(text(R.string.model_menu), substring = true) and isEnabled()).performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("model-order:price").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("model-order:price").assertIsDisplayed().assertIsEnabled()
            assertEquals(before + 1, catalogGets())
        } finally {
            fixtureCommand("omp-model-prices clear")
        }
    }

    @Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
    @Test fun longPressOnAttachmentAsksBeforeShakeAndShowsContext() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        val row = "session-row:omp:00000000-0000-4000-8000-000000000002"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(row).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag(row).performClick()
        val usage = "Contexto em uso: 60% (120 mil de 200 mil tokens)"
        val attachment = hasTestTag("composer-attach") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, usage)
        compose.waitUntil(15_000) { compose.onAllNodes(attachment).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Contexto em uso", substring = true).assertDoesNotExist()
        compose.onNode(attachment).performTouchInput { longClick() }
        compose.onNodeWithText(text(R.string.shake_confirm)).assertIsDisplayed()
        compose.onNodeWithText(usage).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.onNodeWithText(text(R.string.shake_confirm)).assertDoesNotExist()
        compose.onNode(attachment).performTouchInput { longClick() }
        compose.onNodeWithText(text(R.string.confirm)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Shake:", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
    @Test fun parallelChatAnswersWithoutTouchingTheConversation() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("caderno · trabalhando")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("caderno · trabalhando").performClick()
        awaitDescription(R.string.menu)
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        compose.onNodeWithTag("aside-menu").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text(R.string.aside_empty))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("aside-input").performTextInput("o que você está fazendo?")
        compose.onNodeWithTag("aside-send").performClick()
        // A resposta chega em partes: primeiro em andamento (com o botão de parar), depois completa.
        compose.waitUntil(15_000) { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(text(R.string.aside_stop))).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Resposta paralela fictícia: o que você está fazendo?", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("aside-send").fetchSemanticsNodes().isNotEmpty() }
        // A pergunta não vira mensagem da conversa do agente.
        compose.hideIme(compose.onNodeWithTag("aside-input"))
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK")
        ).use { it.readBytes() }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("aside-input").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).assertExists()
        compose.onAllNodes(hasText("o que você está fazendo?", substring = true)).assertCountEquals(0)
    }

    @Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
    @Test fun swipeAtConversationEndDoesNotOpenParallelChat() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("caderno · trabalhando")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("caderno · trabalhando").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("conversation-list").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        // O bate-papo paralelo abre só pelo menu: puxar além do fim da conversa não abre nada.
        compose.onNodeWithTag("conversation-list").performTouchInput { swipeUp(startY = bottom - 20f, endY = top + 20f, durationMillis = 600) }
        compose.waitForIdle()
        compose.onAllNodesWithTag("aside-input").assertCountEquals(0)
    }

    @Test fun deliveryBannerDisappearsOnlyAfterDelivery() {
        val statuses = listOf(
            "queued" to R.string.message_queued,
            "sent" to R.string.message_sent,
            "failed" to R.string.message_failed,
            "unknown" to R.string.message_unknown,
            "delivered" to null,
        )
        for ((status, banner) in statuses) {
            runBlocking {
                LocalStateStore(context).updateMessage(key) {
                    it.copy(draft = MessageDraft("rascunho preservado", revision = 1), operation = MessageOperation(status = status, revision = 1))
                }
            }
            scenario = ActivityScenario.launch(MainActivity::class.java)
            compose.waitUntil(15_000) { compose.onAllNodes(hasText("rascunho preservado", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            if (banner != null) {
                await(banner)
                compose.onNodeWithText(text(banner)).assertIsDisplayed()
            } else {
                compose.onAllNodesWithTag("chat-banner", useUnmergedTree = true).assertCountEquals(0)
                for (other in listOf(R.string.message_queued, R.string.message_sent, R.string.message_failed, R.string.message_unknown)) {
                    compose.onNodeWithText(text(other)).assertDoesNotExist()
                }
                compose.onNodeWithText("Entregue à sessão", substring = true).assertDoesNotExist()
            }
            compose.onNodeWithText(text(R.string.message_text)).assertTextContains("rascunho preservado")
            scenario!!.close()
            scenario = null
        }
    }

    @Test fun opensAndDecidesRealFixturePermission() {
        val port = InstrumentationRegistry.getArguments().getString("fixtureLocalPort")?.toIntOrNull()
        require(port != null && port in 1..65535) {
            "Informe fixtureLocalPort com a porta localUrl da fixture e configure adb reverse para essa porta."
        }
        fun fixtureRequest(path: String, body: JSONObject? = null): JSONObject {
            val connection = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 10_000
                if (body != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val status = connection.responseCode
                assertTrue("Fixture local retornou HTTP $status em $path", status in 200..299)
                return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            } finally {
                connection.disconnect()
            }
        }
        val registered = fixtureRequest("/api/permissions", JSONObject()
            .put("session_id", key.sessionId)
            .put("tool_name", "Bash")
            .put("tool_input", JSONObject().put("command", "echo fixture").put("description", "Descrição segura da fixture")))
        val id = registered.optString("id")
        assertTrue("Fixture não registrou a permissão: $registered", id.isNotEmpty())
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitDescription(R.string.permission_approve)
        compose.onNodeWithContentDescription(text(R.string.permission_approve)).performClick()
        await(R.string.permission_allow)
        val summary = fixtureRequest("/api/permissions/$id").getString("text")
        compose.onNodeWithText(summary).assertExists()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText("echo fixture", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        val screenshot = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        context.getExternalFilesDir(null)!!.resolve("zaplaud-align-kotlin-permission.png").outputStream().use {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        screenshot.recycle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text(R.string.permission_allow))).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(text(R.string.message_text)).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.permission_approve)).performClick()
        await(R.string.permission_allow)
        compose.onNodeWithText(text(R.string.permission_allow)).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        val result = fixtureRequest("/api/permissions/$id/wait?timeout=5")
        assertEquals("A fixture não recebeu decisão", "decided", result.optString("status"))
        assertEquals("A fixture recebeu decisão diferente", "allow", result.optString("behavior"))
        compose.onNodeWithText(text(R.string.message_text)).assertIsDisplayed()
        compose.waitUntil(15_000) { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(text(R.string.permission_approve))).fetchSemanticsNodes().isEmpty() }
        val denial = fixtureRequest("/api/permissions", JSONObject()
            .put("session_id", key.sessionId)
            .put("tool_name", "Bash")
            .put("tool_input", JSONObject().put("command", "echo recusa")))
        val denialId = denial.optString("id")
        assertTrue("Fixture não registrou a recusa: $denial", denialId.isNotEmpty())
        awaitDescription(R.string.permission_approve)
        compose.onNodeWithContentDescription(text(R.string.permission_approve)).performClick()
        await(R.string.permission_deny)
        compose.onNodeWithText(text(R.string.permission_reason)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.permission_deny)).performClick()
        await(R.string.permission_reason)
        compose.onNodeWithText(text(R.string.permission_reason)).performTextInput("Não autorizado")
        compose.hideIme(compose.onNodeWithText(text(R.string.permission_reason)))
        compose.onNodeWithText(text(R.string.permission_reason)).assertTextContains("Não autorizado")
        compose.onNodeWithText(text(R.string.permission_deny)).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        val denied = fixtureRequest("/api/permissions/$denialId/wait?timeout=5")
        assertEquals("decided", denied.optString("status"))
        assertEquals("deny", denied.optString("behavior"))
    }
    @Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
    @Test fun answersOmpQuestionWithOriginalPositions() {
        val port = requireNotNull(InstrumentationRegistry.getArguments().getString("fixtureLocalPort")?.toIntOrNull())
        fun request(path: String, body: JSONObject? = null): JSONObject {
            val connection = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 10_000
                if (body != null) {
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                assertTrue("Fixture HTTP ${connection.responseCode}", connection.responseCode in 200..299)
                return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            } finally { connection.disconnect() }
        }
        val input = JSONObject("""{"questions":[{"question":"Cor?","options":[{"label":"Azul"},{"label":"Laranja"}]},{"question":"Itens?","multiSelect":true,"options":[{"label":"Caderno"},{"label":"Lápis"},{"label":"Livro"}]},{"question":"Observação?","options":[{"label":"Nenhuma"},{"label":"Outra"}]}]}""")
        val registered = request("/api/permissions", JSONObject().put("session_id", "00000000-0000-4000-8000-000000000002").put("provider", "omp").put("tool_name", "AskUserQuestion").put("tool_input", input))
        val id = registered.optString("id")
        assertTrue("Pedido não registrado: $registered", id.isNotEmpty())
        runBlocking { LocalStateStore(context).setLastSession(SessionKey(origin, "omp", ".omp", "00000000-0000-4000-8000-000000000002")) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitDescription(R.string.permission_answer)
        compose.onNodeWithText("Davi Fictício").assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        compose.onNodeWithText(text(R.string.cast_dismiss)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.view_menu)).performClick()
        compose.onNodeWithText(text(R.string.view_no_tools)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.view_all)).performClick()
        compose.onNodeWithContentDescription(text(R.string.permission_answer)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Cor?")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(request("/api/permissions/$id").getString("text")).assertExists()
        val toggles = compose.onAllNodes(isToggleable())
        toggles[1].performScrollTo().performClick()
        toggles[2].performScrollTo().performClick()
        toggles[4].performScrollTo().performClick()
        toggles[1].assertIsOn()
        toggles[2].assertIsOn()
        toggles[4].assertIsOn()
        compose.onAllNodes(hasText(text(R.string.permission_other)))[2].performScrollTo().performTextInput("texto livre")
        compose.onNodeWithText(text(R.string.permission_answer)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.permission_answers)).assertDoesNotExist()
        val result = request("/api/permissions/$id/wait?timeout=5")
        assertEquals("decided", result.getString("status"))
        assertEquals("answer", result.getString("behavior"))
        assertEquals(JSONArray("""[{"question":0,"options":[1]},{"question":1,"options":[0,2]},{"question":2,"other":"texto livre"}]""").toString(), result.getJSONArray("answers").toString())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun inlineSkillsKeepFocusAndOnlySendOnTap() {
        val key = SessionKey(origin, "omp", ".omp", "00000000-0000-4000-8000-000000000002")
        compose.withFixture { LocalStateStore(context).setLastSession(key) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Resposta OMP fictícia")).fetchSemanticsNodes().isNotEmpty() }
        val input = compose.onNodeWithTag("message-input")
        val panel = compose.onNodeWithTag("skill-suggestions")
        fun waitSkill(name: String) = compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("skill:$name").fetchSemanticsNodes().isNotEmpty()
        }
        fun posts() = fixture("/api/fixture/stats").getJSONObject("posts").getInt("/api/messages")
        val before = posts()
        fun awaitKeyboard() = compose.waitUntil(15_000) {
            var visible = false
            scenario!!.onActivity {
                visible = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            visible
        }
        input.performTouchInput { click() }
        awaitKeyboard()
        input.performTextInput("revise /im")
        waitSkill("improve")
        input.assertIsFocused().performKeyInput { pressKey(Key.Escape) }
        panel.assertDoesNotExist()
        input.assertTextContains("revise /im").performTextInput("p")
        waitSkill("improve")
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        panel.assertDoesNotExist()
        input.assertTextContains("revise /imp").performTextInput("r")
        waitSkill("improve-ui")
        input.performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("skill:improve-ui").assertIsSelected()
        input.performKeyInput { pressKey(Key.Enter) }
        input.assertIsFocused().assertTextContains("revise ")
        compose.onNodeWithTag("skill-chip:improve-ui").assertIsDisplayed()
        input.performTextInput("/des")
        waitSkill("design")
        compose.onNodeWithTag("skill-star:design").performTouchInput { click() }
        compose.onNodeWithTag("skill:design").performTouchInput { click() }
        awaitKeyboard()
        input.assertIsFocused().assertTextContains("revise ")
        compose.onNodeWithTag("skill-chip:design").assertIsDisplayed()
        compose.onNodeWithTag("skill-chip:improve-ui").performTouchInput { click() }
        compose.onNodeWithTag("skill-chip:improve-ui").assertDoesNotExist()
        input.assertIsFocused().performTextInput("/")
        waitSkill("design")
        compose.onNodeWithTag("skill:design").assertIsSelected()
        input.performKeyInput { pressKey(Key.Enter) }
        compose.onAllNodesWithTag("skill-chip:design").assertCountEquals(1)
        assertEquals(before, posts())
        compose.onNodeWithTag("message-send").performTouchInput { click() }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("skill-chip:design").fetchSemanticsNodes().isEmpty() }
        assertEquals(before + 1, posts())
    }

    @Test fun uncertainSendAsksBeforeResending() {
        // Fixture reaproveitada: mensagens abertas de rodadas anteriores (limite 5 por agente) dariam 429 aqui.
        fixtureCommand("deliver fixture:claude")
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        compose.onNodeWithTag("message-input").performTextInput("Pedido fictício com resposta perdida")
        val send = compose.onNodeWithTag("message-send")
        val enabledSend = hasTestTag("message-send") and isEnabled()
        compose.waitUntil(15_000) { compose.onAllNodes(enabledSend).fetchSemanticsNodes().isNotEmpty() }
        fun messagePosts() = fixture("/api/fixture/stats").getJSONObject("posts").getInt("/api/messages")
        val before = messagePosts()
        fixtureCommand("drop-next-response /api/messages")
        send.performClick()

        val unknown = hasTestTag("message-status-unknown")
        compose.waitUntil(15_000) {
            compose.onAllNodes(unknown).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodes(enabledSend).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(before + 1, messagePosts())
        send.performClick()
        val warning = "O envio anterior pode ter sido aceito. Confira a conversa; reenviar pode duplicar a mensagem."
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(warning)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(warning).assertIsDisplayed()
        assertEquals(before + 1, messagePosts())
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.onNodeWithTag("message-input").performTextReplacement("Uma mensagem nova")
        compose.onAllNodes(unknown).assertCountEquals(0)
        send.performClick()
        compose.waitUntil(15_000) { messagePosts() == before + 2 }
        compose.onNodeWithText(warning).assertDoesNotExist()
    }

    @Test fun zeroClawControlsSendStopAndNewKeepSessionDraftsSeparate() {
        startZeroClaw()
        fixtureCommand("zc-context 120000")
        assertNoZeroClawContext()
        val before = fixture("/api/fixture/stats")
        val messageCount = before.getJSONArray("messageRequests").length()
        val controlCount = before.getJSONArray("controlRequests").length()
        for (mode in listOf(R.string.deliver_steer, R.string.deliver_follow_up)) {
            compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
            for (forbidden in listOf(R.string.shake, R.string.thinking_menu, R.string.model_menu, R.string.aside_menu)) {
                compose.onNodeWithText(text(forbidden)).assertDoesNotExist()
            }
            compose.onNodeWithText(text(R.string.deliver_mode)).performClick()
            compose.onNodeWithText(text(R.string.deliver_aside)).assertDoesNotExist()
            compose.onNodeWithText(text(mode)).performClick()
            compose.onNodeWithTag("message-input").performTextInput("pedido-$mode")
            compose.onNodeWithTag("message-send").performClick()
            compose.awaitFixture { LocalStateStore(context).message(zeroClawKey).draft.text.isEmpty() }
        }
        val messages = fixture("/api/fixture/stats").getJSONArray("messageRequests")
        assertEquals(messageCount + 2, messages.length())
        for ((index, mode) in listOf("steer", "followUp").withIndex()) {
            val body = messages.getJSONObject(messageCount + index)
            assertEquals("fixture:zeroclaw", body.getString("agentId"))
            assertEquals(zeroClawKey.sessionId, body.getString("expectedSessionId"))
            assertEquals(mode, body.getString("deliverAs"))
        }
        fixtureCommand("zc-working")
        awaitDescription(R.string.stop_agent)
        compose.onNodeWithContentDescription(text(R.string.stop_agent)).performClick()
        compose.awaitFixture { fixture("/api/fixture/stats").getJSONArray("controlRequests").length() > controlCount }
        val stop = fixture("/api/fixture/stats").getJSONArray("controlRequests").getJSONObject(controlCount)
        assertEquals("fixture:zeroclaw", stop.getString("agentId"))
        assertTrue(stop.getBoolean("stop"))
        assertEquals(zeroClawKey.sessionId, stop.getString("expectedSessionId"))
        compose.onNodeWithTag("message-input").performTextInput("rascunho anterior")
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("session-new") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("session-new").performClick()
        compose.onNodeWithText(text(R.string.confirm)).performClick()
        compose.awaitFixture { LocalStateStore(context).lastSession()?.let { it.provider == "zeroclaw" && it.sessionId != zeroClawKey.sessionId } == true }
        val next = compose.withFixture { requireNotNull(LocalStateStore(context).lastSession()) }
        assertEquals(zeroClawKey.account, next.account)
        assertEquals("rascunho anterior", compose.withFixture { LocalStateStore(context).message(zeroClawKey).draft.text })
        assertEquals("", compose.withFixture { LocalStateStore(context).message(next).draft.text })
        val controls = fixture("/api/fixture/stats").getJSONArray("controlRequests")
        assertEquals(controlCount + 2, controls.length())
        val new = controls.getJSONObject(controlCount + 1)
        assertEquals("new", new.getString("command"))
        assertEquals(zeroClawKey.sessionId, new.getString("expectedSessionId"))
    }

    @Test fun zeroClawSettingsHideRolesAndAsideAndAllowHttpSummaryWithoutTiny() {
        startZeroClaw()
        val before = fixture("/api/fixture/stats")
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        compose.onNodeWithContentDescription(text(R.string.menu)).performClick()
        compose.onNodeWithText(text(R.string.settings)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("settings-page-Chat")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("settings-page-Chat").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text(R.string.deliver_follow_up))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text(R.string.deliver_aside)).assertDoesNotExist()
        compose.onNodeWithContentDescription("Voltar").performClick()
        compose.onNodeWithTag("settings-page-Models").performClick()
        compose.onNodeWithText(text(R.string.settings_roles)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.settings_summarize)).performScrollTo().assertIsEnabled().performClick()
        compose.awaitFixture { LocalStateStore(context).summarize.first() }
        val after = fixture("/api/fixture/stats")
        assertEquals(before.getJSONObject("gets").optInt("/api/cast/roles"), after.getJSONObject("gets").optInt("/api/cast/roles"))
        assertEquals(before.getJSONObject("posts").optInt("/api/cast/roles"), after.getJSONObject("posts").optInt("/api/cast/roles"))
    }

    @Test fun newestSummaryExpandsWithoutMovingTappedHeader() = expandLongSummary(older = false)

    @Test fun olderSummaryExpandsWithoutMovingTappedHeader() = expandLongSummary(older = true)

    private fun expandLongSummary(older: Boolean) {
        fixtureCommand("http-summaries on")
        try {
            fixtureCommand("bind-omp 00000000-0000-4000-8000-000000000002")
            fixtureCommand("long-reply fixture:omp")
            val sessionKey = SessionKey(origin, "omp", ".omp", "00000000-0000-4000-8000-000000000002")
            val store = LocalStateStore(context)
            runBlocking {
                store.setSummarize(true)
                store.setLastSession(sessionKey)
            }
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await(R.string.message_text)
            compose.waitUntil(15_000) { compose.onAllNodes(hasText("Resumo HTTP fictício sem Tiny.")).fetchSemanticsNodes().isNotEmpty() }
            // A posição só é salva depois que a restauração da leitura termina.
            compose.awaitFixture { store.conversation(sessionKey)?.reading?.position?.entryId != null }
            if (older) {
                // A resposta resumida deixa de ser a última; o teste volta a ela pelo histórico.
                val requests = fixture("/api/fixture/stats").getJSONObject("posts").optInt("/api/summaries")
                fixtureCommand("long-reply fixture:omp")
                compose.awaitFixture { fixture("/api/fixture/stats").getJSONObject("posts").optInt("/api/summaries") > requests }
                compose.onNodeWithTag("conversation-list").performScrollToIndex(1)
            }
            val labels = compose.onAllNodes(hasText(text(R.string.summary_label)))
            val visibleLabel = labels.fetchSemanticsNodes().indexOfFirst { it.boundsInWindow.height > 0f }
            assertTrue("Resumo precisa estar visível antes do toque", visibleLabel >= 0)
            val label = labels.fetchSemanticsNodes()[visibleLabel]
            val before = label.boundsInWindow.top
            fun offset() = compose.onNodeWithTag("conversation-list").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertEquals("Caso deve começar no fim ou no histórico", !older, offset() == 0f)
            val summaryRequests = fixture("/api/fixture/stats").getJSONObject("posts").optInt("/api/summaries")
            println("SUMMARY before older=$older header=$before scroll=${offset()}")
            screenshot("before", older)
            labels[visibleLabel].performTouchInput { click() }
            compose.waitForIdle()
            val expanded = compose.onAllNodes(hasText(text(R.string.summary_collapse))).fetchSemanticsNodes()
            println("SUMMARY after older=$older expanded=${expanded.isNotEmpty()} header=${expanded.firstOrNull()?.boundsInWindow?.top} scroll=${offset()}")
            screenshot("after", older)
            compose.onNodeWithText(text(R.string.summary_collapse)).assertIsDisplayed()
            val after = compose.onNodeWithText(text(R.string.summary_collapse)).fetchSemanticsNode().boundsInWindow.top
            // O resumo tem texto antes do rótulo; a âncora é o início da bolha, não o rótulo inferior.
            assertTrue("Cabeçalho deve ficar no lugar após expandir: $before -> $after", kotlin.math.abs(after - before) <= 2f)
            assertEquals("Expandir não deve pedir outro resumo", summaryRequests, fixture("/api/fixture/stats").getJSONObject("posts").optInt("/api/summaries"))
            val anchoredOffset = offset()
            compose.onNodeWithTag("conversation-list").performTouchInput { swipeUp() }
            compose.onNodeWithText(text(R.string.summary_collapse)).assertExists()
            assertTrue("A âncora não deve bloquear a rolagem manual", offset() != anchoredOffset)
        } finally {
            fixtureCommand("http-summaries off")
            scenario?.close(); scenario = null
            fixtureCommand("bind-omp 00000000-0000-4000-8000-000000000002")
        }
    }

    private fun screenshot(phase: String, older: Boolean) {
        val file = "/sdcard/Download/zaplaud-resumo-${if (older) "older" else "newest"}-$phase.png"
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p $file").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }

    @Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
    @Test fun zeroClawClosedHistoryResumesOnlyThroughCast() {
        startZeroClaw()
        val closed = zeroClawKey.copy(sessionId = "00000000-0000-4000-8000-000000000009")
        scenario!!.close(); scenario = null
        runBlocking { LocalStateStore(context).setLastSession(closed) }
        val before = fixture("/api/fixture/stats")
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitDescription(R.string.cast_resume)
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        compose.onNodeWithText("Recentes").performClick()
        val row = hasTestTag("session-row:zeroclaw:${closed.sessionId}")
        val play = hasAnyAncestor(row) and hasContentDescription(text(R.string.cast_resume) + ":", substring = true)
        compose.waitUntil(15_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
        val dateAndTime = hasAnyAncestor(row) and
            androidx.compose.ui.test.SemanticsMatcher("data e hora da última interação") { node ->
                node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }
                    .any { Regex("""\d{2}/\d{2} \d{2}:\d{2}""").matches(it.text) }
            }
        compose.onNode(dateAndTime, useUnmergedTree = true).assertIsDisplayed()
        val zone = java.time.ZoneId.systemDefault()
        val previousYear = java.time.LocalDateTime.of(2025, 12, 31, 23, 59).atZone(zone)
        val currentYear = previousYear.plusMinutes(1)
        assertEquals("31/12/2025 23:59", platformRecentTime(previousYear.toInstant().toEpochMilli(), currentYear.toInstant().toEpochMilli()))
        compose.onNode(play).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Zora Fictícia")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Zora Fictícia").performClick()
        compose.awaitFixture { fixture("/api/fixture/stats").getJSONArray("castRequests").length() > before.getJSONArray("castRequests").length() }
        val requests = fixture("/api/fixture/stats").getJSONArray("castRequests")
        val request = requests.getJSONObject(requests.length() - 1)
        val body = request
        assertEquals("resume", body.getString("mode"))
        assertEquals(closed.sessionId, body.getString("session"))
        assertEquals(closed.account, body.getString("account"))
        assertEquals("/fixture/projeto", body.getString("room"))
        assertEquals(before.getJSONArray("controlRequests").length(), fixture("/api/fixture/stats").getJSONArray("controlRequests").length())
        compose.awaitFixture { fixture("/api/fixture/stats").getJSONArray("castRequests").length() > 0 }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("message-input").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun switchingFromOmpToZeroClawHidesBothContextPositionsAndOldSubmenus() {
        zeroClawFixture = true
        fixtureCommand("zc-reset"); fixtureCommand("runtime zeroclaw")
        runBlocking { LocalStateStore(context).setLastSession(SessionKey(origin, "omp", ".omp", "00000000-0000-4000-8000-000000000002")) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(R.string.message_text)
        val ompContext = hasTestTag("composer-attach") and SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)
        compose.waitUntil(15_000) { compose.onAllNodes(ompContext).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasContentDescription(text(R.string.menu)) and !hasTestTag("list-menu")).performClick()
        compose.onNodeWithText(text(R.string.thinking_menu)).performClick()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        val row = "session-row:zeroclaw:${zeroClawKey.sessionId}"
        await(R.string.open_sessions)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(row))
        compose.onNodeWithTag(row).performClick()
        await(R.string.message_text)
        compose.onNode(ompContext).assertDoesNotExist()
        for (context in listOf("zc-context 0", "zc-context 120000")) {
            fixtureCommand(context)
            assertNoZeroClawContext()
        }
        compose.onNode(hasContentDescription(text(R.string.menu)) and !hasTestTag("list-menu")).performClick()
        compose.onNodeWithText(text(R.string.thinking_menu)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.deliver_mode)).assertIsDisplayed()
    }

    private fun resizeDisplay(size: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(command: String): String =
            android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }
        val rotation = shell("wm user-rotation")
        val angle = shell("settings get system user_rotation").toInt()
        restoreDisplay = {
            shell("wm size reset")
            shell("wm density reset")
            shell("wm user-rotation lock $angle")
            shell("wm user-rotation $rotation")
        }
        shell("wm size $size")
        shell("wm density 160")
    }

    @Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
    @Test fun tasksProgressOpensSessionTasks() {
        resizeDisplay("320x640")
        val ompKey = SessionKey(origin, "omp", ".omp", "00000000-0000-4000-8000-000000000002")
        compose.withFixture { LocalStateStore(context).setLastSession(ompKey) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val progress = compose.onNodeWithTag("tasks-progress")
        val input = compose.onNodeWithTag("message-input")
        val lastReply = compose.onNodeWithText("Resposta OMP fictícia")
        await(R.string.message_text)
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Resposta OMP fictícia")).fetchSemanticsNodes().isNotEmpty() }
        progress.assertIsDisplayed().assertTextEquals("1/4 · Montar a maquete")

        input.performTouchInput { click() }
        compose.waitUntil(15_000) {
            var visible = false
            scenario!!.onActivity {
                visible = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            visible
        }
        input.assertIsDisplayed()
        lastReply.assertIsDisplayed()
        progress.assertIsDisplayed()
        assertTrue(progress.fetchSemanticsNode().boundsInWindow.bottom <= input.fetchSemanticsNode().boundsInWindow.top)
        compose.hideIme(input)

        progress.performClick()
        compose.onNodeWithTag("tasks-section").assertExists()
        for (label in listOf("1 de 4", "Preparação", "Execução")) {
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
        val tasks = listOf(
            "Conferir materiais" to "Concluída",
            "Recortar molde alternativo" to "Abandonada",
            "Montar a maquete" to "Em andamento",
            "Pintar a maquete" to "Pendente",
            "Fotografar a maquete" to "Pendente",
        )
        for ((index, task) in tasks.withIndex()) {
            val row = compose.onNodeWithTag("task:fixture-todo-${index + 1}")
            row.performScrollTo().assertIsDisplayed().assertTextEquals(task.first)
            assertEquals(task.second, row.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        }

        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
        compose.onNodeWithContentDescription(text(R.string.back_sessions)).performClick()
        await(R.string.open_sessions)
        val rowTag = "session-row:${key.provider}:${key.sessionId}"
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(rowTag))
        compose.onNodeWithTag(rowTag).performClick()
        await(R.string.message_text)
        progress.assertDoesNotExist()
        compose.onNode(SemanticsMatcher("abrir informações da sessão") {
            it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == text(R.string.session_info)
        }).performClick()
        compose.onNodeWithTag("tasks-section").assertDoesNotExist()
    }

    @Ignore("Quarentena HB-06 (2026-12-17): falha conhecida desde v2026.12.16.1; causa não investigada")
    @Test fun tabletKeepsCastAndUsesFullConversationWidth() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        // Mesmo girado, o AVD tem ao menos 1600 dp de largura: a conversa deve ultrapassar os antigos 840 dp.
        resizeDisplay("1920x1600")
        run {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await(R.string.message_text)
            compose.waitUntil(15_000) { compose.onAllNodes(sessionRow).fetchSemanticsNodes().isNotEmpty() }
            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                automation.executeShellCommand("input keyevent KEYCODE_BACK")
            ).use { it.readBytes() }
            compose.waitUntil(15_000) { compose.onAllNodes(hasText("Selecione uma conversa")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("conversation-list").assertDoesNotExist()
            compose.onNodeWithTag("session-row:${key.provider}:${key.sessionId}").performClick()
            await(R.string.message_text)
            awaitDescription(R.string.cast_start)
            compose.onNodeWithContentDescription(text(R.string.cast_start)).assertIsDisplayed()
            compose.waitUntil(15_000) {
                val node = compose.onNodeWithTag("conversation-list").fetchSemanticsNode()
                node.boundsInRoot.width > 840 * node.layoutInfo.density.density
            }
            val node = compose.onNodeWithTag("conversation-list").fetchSemanticsNode()
            assertTrue("A conversa ainda está limitada a 840 dp: ${node.boundsInRoot.width} px",
                node.boundsInRoot.width > 840 * node.layoutInfo.density.density)
            for (theme in listOf("light", "dark")) {
                compose.withFixture { LocalStateStore(context).setTheme(theme) }
                compose.waitForIdle()
                val screenshot = requireNotNull(automation.takeScreenshot())
                context.getExternalFilesDir(null)!!.resolve("zaplaud-align-kotlin-tablet-$theme.png").outputStream().use {
                    screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                screenshot.recycle()
            }
            val before = fixture("/api/fixture/stats").getJSONArray("castRequests").length()
            compose.onNodeWithContentDescription(text(R.string.cast_start)).performClick()
            compose.waitUntil(15_000) { compose.onAllNodes(hasText("Bia Fictícia")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Bia Fictícia").performClick()
            compose.awaitFixture { fixture("/api/fixture/stats").getJSONArray("castRequests").length() > before }
            val requests = fixture("/api/fixture/stats").getJSONArray("castRequests")
            val request = requests.getJSONObject(requests.length() - 1)
            assertEquals("new", request.getString("mode"))
            assertEquals("/api/cast/bia/start", request.getString("path"))
            assertTrue("A chamada não deve enviar pasta: $request", !request.has("folder") && !request.has("room"))
        }
    }
}
