package br.com.xlinx.habblaud

import android.content.ContentUris
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.xlinx.habblaud.data.HabblaudApi
import br.com.xlinx.habblaud.data.LocalStateStore
import br.com.xlinx.habblaud.data.SessionKey
import br.com.xlinx.habblaud.data.initializeStorage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

@RunWith(AndroidJUnit4::class)
class FixtureFilesInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val arguments = InstrumentationRegistry.getArguments()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val name get() = requireNotNull(arguments.getString("filesName"))
    private val expected = "Arquivo fictício de aceitação.\n".toByteArray(Charsets.UTF_8)

    @Before fun prepare() {
        check(arguments.getString("fixture") == "true") { "Execute scripts/android-files-instrumented.py." }
        assumeTrue("Downloads público exige Android 10 ou posterior", Build.VERSION.SDK_INT >= 29)
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, android.Manifest.permission.POST_NOTIFICATIONS
            )
        }
        initializeStorage(context)
        runBlocking { LocalStateStore(context).clear() }
    }

    @After fun cleanup() {
        scenario?.close()
        if (Build.VERSION.SDK_INT >= 29 && arguments.getString("filesName") != null) {
            downloads().forEach { context.contentResolver.delete(it, null, null) }
        }
        compose.withFixture { LocalStateStore(context).clear() }
    }

    private fun awaitTag(tag: String) = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    private fun declineNotificationPromptIfNeeded() {
        if (runBlocking { LocalStateStore(context).notificationPreference() } != null) return
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("Agora não").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithText("Agora não").performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("Agora não").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
    }

    private fun login(argument: String): String {
        val origin = requireNotNull(arguments.getString(argument))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario!!.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        compose.waitUntil(30_000) {
            compose.onRoot().fetchSemanticsNode().boundsInRoot.let { it.height > it.width }
        }
        awaitTag("server-url")
        compose.onNodeWithTag("server-url").performTextReplacement(origin)
        compose.onNodeWithTag("username").performTextInput("android-test")
        compose.onNodeWithTag("password").performTextInput("android-test")
        compose.hideIme(compose.onNodeWithTag("password"))
        compose.onNodeWithTag("login-submit").performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText(context.getString(R.string.http_login_title)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("http-confirm", useUnmergedTree = true).performClick()
        declineNotificationPromptIfNeeded()
        compose.waitUntil(30_000) {
            compose.onAllNodesWithContentDescription(context.getString(R.string.menu)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(context.getString(R.string.menu)).performClick()
        compose.onNodeWithTag("files-menu").performClick()
        awaitTag("files-sheet")
        return origin
    }

    private fun downloads(): List<android.net.Uri> {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        return context.contentResolver.query(
            collection, arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} = ?", arrayOf(name), null
        )!!.use { cursor ->
            buildList { while (cursor.moveToNext()) add(ContentUris.withAppendedId(collection, cursor.getLong(0))) }
        }
    }

    @Test fun navigatesSubfolderAndSavesExactBytesInPublicDownloads() {
        assertEquals("Nome exclusivo não pode existir antes do teste", emptyList<android.net.Uri>(), downloads())
        login("filesOrigin")
        awaitTag("files-entry:documentos")
        compose.onNodeWithTag("files-entry:documentos").performClick()
        awaitTag("files-download:$name")
        for (theme in listOf("light", "dark")) {
            compose.withFixture { LocalStateStore(context).setTheme(theme) }
            compose.waitForIdle()
            val screenshot = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            try {
                requireNotNull(context.getExternalFilesDir(null)).resolve("files-phone-$theme.png").outputStream().use {
                    check(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { screenshot.recycle() }
        }
        compose.onNodeWithTag("files-entry:$name").performClick()
        val preview = hasText(expected.decodeToString().trimEnd()) and hasAnyAncestor(isDialog())
        compose.waitUntil(15_000) { compose.onAllNodes(preview).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(preview).assertIsDisplayed()
        assertEquals("Visualizar não deve salvar o arquivo", emptyList<android.net.Uri>(), downloads())
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        compose.waitUntil(5_000) { compose.onAllNodes(preview).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("files-sheet").assertIsDisplayed()
        compose.onNodeWithTag("files-download:$name").performScrollTo().assertIsDisplayed().performClick()
        awaitTag("files-completed:$name")
        val saved = downloads()
        assertEquals("Um arquivo deve ser publicado em Downloads", 1, saved.size)
        val bytes = context.contentResolver.openInputStream(saved.single())!!.use { it.readBytes() }
        assertArrayEquals(expected, bytes)
        assertEquals(1, context.contentResolver.delete(saved.single(), null, null))
        assertEquals(emptyList<android.net.Uri>(), downloads())
    }

    @Test fun gifAnimatesInConversationAndFullscreenAndWaitsForTapWithReducedMotion() {
        val setting = "global animator_duration_scale"
        val previousScale = shell("settings get $setting").trim()
        try {
            shell("settings put $setting 1")
            val origin = requireNotNull(arguments.getString("filesOrigin"))
            compose.withFixture {
                val store = LocalStateStore(context)
                HabblaudApi(origin).use { it.login("android-test", "android-test") }
                store.addServer(origin)
                store.setLastSession(SessionKey(origin, "claude", ".claude", "00000000-0000-4000-8000-000000000001"))
            }
            scenario = ActivityScenario.launch(MainActivity::class.java)
            declineNotificationPromptIfNeeded()
            val gif = hasContentDescription("GIF animado")
            val dialog = hasAnyAncestor(isDialog())
            val inline = compose.onNode(gif and !dialog)
            val fullscreen = compose.onNode(gif and dialog)
            awaitTag("conversation-list")
            compose.waitUntil(15_000) {
                compose.onAllNodes(gif).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            assertGifChanges("conversa", inline)
            inline.performClick()
            fullscreen.assertIsDisplayed()
            assertGifChanges("tela cheia", fullscreen)
            compose.onNode(dialog and hasClickAction()).performClick()

            val conversation = compose.onNodeWithTag("conversation-list")
            conversation.performScrollToIndex(14)
            inline.assertIsNotDisplayed()
            conversation.performScrollToIndex(0)
            assertGifChanges("após rolar de volta", inline)

            shell("settings put $setting 0")
            compose.waitUntil(10_000) { inline.isDisplayed() && gifPixel(inline) == Color.Red.toArgb() }
            repeat(3) {
                val nextSample = SystemClock.uptimeMillis() + 300
                compose.waitUntil(5_000) { SystemClock.uptimeMillis() >= nextSample }
                assertEquals("Sem toque deve continuar no primeiro quadro", Color.Red.toArgb(), gifPixel(inline))
            }
            inline.performClick()
            assertGifChanges("após toque", inline)
        } finally {
            if (previousScale == "null") shell("settings delete $setting")
            else shell("settings put $setting $previousScale")
        }
    }

    private fun assertGifChanges(label: String, node: SemanticsNodeInteraction) {
        val palette = listOf(Color.Red, Color.Green, Color.Blue, Color.Yellow).map { it.toArgb() }
        var first = 0
        compose.waitUntil(10_000) {
            if (!node.isDisplayed()) false else {
                first = gifPixel(node)
                first in palette
            }
        }
        val started = SystemClock.uptimeMillis()
        compose.waitUntil(5_000) {
            SystemClock.uptimeMillis() - started >= 275 && gifPixel(node).let { it in palette && it != first }
        }
        Log.i("ZaplaudGifTest", "$label: quadros diferentes em ${SystemClock.uptimeMillis() - started} ms")
    }

    private fun gifPixel(node: SemanticsNodeInteraction): Int {
        val pixels = node.captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2].toArgb()
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ).bufferedReader().use { it.readText() }

    @Test fun fixtureWithoutTerminalRejectsFilesWith403() {
        val origin = login("filesDeniedOrigin")
        awaitTag("files-error")
        compose.onNodeWithTag("files-error").assertTextContains("arquivos desligados", substring = true)
        runBlocking {
            HabblaudApi(origin).use { api ->
                val connection = URL("$origin/api/files").openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 5_000
                    connection.readTimeout = 5_000
                    connection.setRequestProperty("Cookie", requireNotNull(api.cookies.requestHeader("$origin/api/files")))
                    assertEquals(403, connection.responseCode)
                } finally { connection.disconnect() }
            }
        }
    }
}
