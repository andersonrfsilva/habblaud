package br.com.xlinx.habblaud

import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopUpdateTest {
    private val temp = createTempDirectory().toFile()
    private val root = File(temp, "instalação com espaço")
    private val updates = File(temp, "updates")
    private val opened = File(temp, "aberto")
    private val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val app = "zaplaud-linux-x64"
    private val processes = mutableListOf<Process>()

    @AfterTest fun clean() {
        processes.forEach { it.destroyForcibly() }
        temp.setWritable(true)
        temp.deleteRecursively()
    }

    private fun sign(bytes: ByteArray, app: String = this.app, version: String = "1.18.31", keys: KeyPair = this.keys): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return bytes + Signature.getInstance("Ed25519").run {
            initSign(keys.private)
            update("$app\n$version\n$sha\n".encodeToByteArray())
            sign()
        }
    }

    private fun file(bytes: ByteArray) = File(temp, "baixado").apply { writeBytes(bytes) }

    private fun script(file: File, body: String) {
        file.parentFile.mkdirs()
        file.writeText("#!/bin/sh\n$body\n")
        file.setExecutable(true)
    }

    private fun command(vararg command: String) =
        ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.INHERIT).start().run {
            val output = inputStream.bufferedReader().readText()
            assertEquals(0, waitFor(), command.joinToString(" "))
            output.trim()
        }

    private fun version(directory: File, version: String, exit: Int = 0) {
        script(File(directory, "launch"), "echo $version >> '$opened'; exit $exit")
        script(File(directory, "zaplaud"), "")
        File(directory, "VERSION").writeText("$version\n")
    }

    private fun pack(declared: String, exit: Int = 0): ByteArray {
        val content = File(temp, "conteúdo").apply { deleteRecursively() }
        version(content, declared, exit)
        val target = File(temp, "pacote.tar.gz")
        command("tar", "-czf", target.path, "-C", content.path, ".")
        return target.readBytes()
    }

    private fun installed(vararg versions: String) {
        versions.forEach { version(File(root, "versions/$it"), it) }
        Files.createSymbolicLink(File(root, "current").toPath(), Path.of("versions", versions.last()))
    }

    private fun current() = Files.readSymbolicLink(File(root, "current").toPath()).toString()
    private fun versions() = File(root, "versions").list().orEmpty().toSet()
    private fun running() = ProcessBuilder("sleep", "30").start().also { processes += it }

    private fun host(install: DesktopInstall, quit: () -> Unit = {}): DesktopUpdateHost {
        updates.mkdirs()
        return DesktopUpdateHost(app, "tar.gz", "1.18.30", install, updates, keys.public, quit)
    }

    private fun release(bytes: ByteArray) = AppRelease("1.18.31", "0".repeat(64), bytes.size.toLong())

    private fun eventually(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!condition()) {
            assertTrue(System.nanoTime() < deadline, message)
            Thread.sleep(20)
        }
    }

    @Test fun acceptsOnlyThePackageSignedForThisAppAndVersion() {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val target = File(temp, "pacote")
        openSignedPackage(file(sign(bytes)), app, "1.18.31", keys.public, target)
        assertContentEquals(bytes, target.readBytes())

        val signed = sign(bytes)
        val rejected = mapOf(
            "byte alterado" to signed.copyOf().also { it[100_000] = 0x7f },
            "assinatura alterada" to signed.copyOf().also { it[signed.size - 1] = 0x7f },
            "outra chave" to sign(bytes, keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()),
            "outro app" to sign(bytes, app = "zaplaud-macos-arm64"),
            "outra versão" to sign(bytes, version = "1.18.32"),
            "sem assinatura" to bytes,
            "só a assinatura" to sign(ByteArray(0)),
            "menor que a assinatura" to ByteArray(63),
        )
        for ((name, content) in rejected) {
            assertFailsWith<AppReleaseMismatch>(name) { openSignedPackage(file(content), app, "1.18.31", keys.public, target) }
        }
    }

    @Test fun embeddedKeyIsValid() {
        assertEquals("EdDSA", updateKey().algorithm)
    }

    @Test fun rejectedPackageLeavesNothingBehind() {
        installed("1.18.30")
        val host = host(LinuxInstall(root, "1.18.30"))
        val wrongVersion = sign(pack("1.18.32"))
        // Um pacote válido com um byte trocado cai antes de extrair.
        val changed = sign(pack("1.18.31")).also { it[20] = (it[20] + 1).toByte() }
        for (content in listOf(wrongVersion, changed)) {
            updates.mkdirs()
            assertFailsWith<AppReleaseMismatch> { host.check(file(content), release(content)) }
            assertFalse(updates.exists())
            assertEquals(setOf("1.18.30"), versions())
            assertEquals("versions/1.18.30", current())
        }
    }

    @Test fun linuxSwapsVersionsAndOpensAfterTheAppExits() {
        installed("1.18.28", "1.18.29", "1.18.30")
        val app = running()
        var quit = false
        val host = host(LinuxInstall(root, "1.18.30", listOf(listOf("setsid")), app.pid())) { quit = true }
        val bytes = sign(pack("1.18.31"))
        host.check(file(bytes), release(bytes))
        assertEquals("versions/1.18.30", current())
        host.check(file(bytes), release(bytes))

        runBlocking { host.install(file(bytes), release(bytes)) }
        assertTrue(quit)
        assertEquals("versions/1.18.31", current())
        assertEquals(setOf("1.18.30", "1.18.31"), versions())
        Thread.sleep(500)
        assertFalse(opened.exists(), "abriu antes de o app sair")
        app.destroy()
        eventually("não reabriu") { opened.isFile && opened.readText() == "1.18.31\n" }
    }

    @Test fun linuxGoesBackWhenTheNewVersionFailsToOpen() {
        installed("1.18.30")
        val app = running()
        val host = host(LinuxInstall(root, "1.18.30", listOf(listOf("setsid")), app.pid()))
        val bytes = sign(pack("1.18.31", exit = 3))
        host.check(file(bytes), release(bytes))
        runBlocking { host.install(file(bytes), release(bytes)) }
        app.destroy()
        eventually("não voltou") { opened.isFile && opened.readText() == "1.18.31\n1.18.30\n" }
        assertEquals("versions/1.18.30", current())
    }

    @Test fun linuxUndoesTheSwapWhenNothingCanReopenTheApp() {
        installed("1.18.29", "1.18.30")
        var quit = false
        val host = host(LinuxInstall(root, "1.18.30", listOf(listOf("/nao/existe"), listOf("false")))) { quit = true }
        val bytes = sign(pack("1.18.31"))
        host.check(file(bytes), release(bytes))
        assertFailsWith<AppInstallException> { runBlocking { host.install(file(bytes), release(bytes)) } }
        assertFalse(quit)
        assertEquals("versions/1.18.30", current())
        assertEquals(setOf("1.18.29", "1.18.30", "1.18.31"), versions())
    }

    @Test fun reportsAFolderItCannotWrite() {
        installed("1.18.30")
        val bytes = sign(pack("1.18.31"))
        root.setWritable(false)
        try {
            assertFailsWith<AppInstallException> { host(LinuxInstall(root, "1.18.30")).check(file(bytes), release(bytes)) }
        } finally {
            root.setWritable(true)
        }
        assertFailsWith<AppInstallException> {
            MacInstall(File(temp, "AppTranslocation/X/d/Zaplaud Nativo.app")).requireWritable()
        }
    }

    private val bundle = File(temp, "Aplicativos/Zaplaud Nativo.app")
    private val previous = File(temp, "Aplicativos/.Zaplaud Nativo.previous.app")

    private fun bundle(app: File, version: String) =
        File(app, "Contents/Resources/VERSION").run { parentFile.mkdirs(); writeText("$version\n") }

    private fun bundled(app: File) = File(app, "Contents/Resources/VERSION").readText().trim()

    private fun macPack(version: String): ByteArray {
        val content = File(temp, "mac").apply { deleteRecursively() }
        bundle(File(content, "Zaplaud Nativo.app"), version)
        val target = File(temp, "mac.zip")
        command("tar", "-czf", target.path, "-C", content.path, ".")
        return sign(target.readBytes())
    }

    private fun mac(pid: Long, codesign: String = "exit 0"): MacInstall {
        val tools = File(temp, "ferramentas")
        script(File(tools, "ditto"), "[ \"$1 $2\" = '-x -k' ] && exec tar -xzf \"$3\" -C \"$4\"")
        script(File(tools, "codesign"), codesign)
        script(File(tools, "open"), "printf '%s\\n' \"$*\" > '$opened'")
        return MacInstall(bundle, "$tools/ditto", "$tools/codesign", "$tools/open", pid)
    }

    @Test fun macSwapsTheBundleAndOpensAfterTheAppExits() {
        bundle(bundle, "1.18.30")
        bundle(previous, "1.18.29")
        val app = running()
        val host = host(mac(app.pid()))
        val bytes = macPack("1.18.31")
        host.check(file(bytes), release(bytes))
        assertEquals("1.18.30", bundled(bundle))
        runBlocking { host.install(file(bytes), release(bytes)) }
        assertEquals("1.18.31", bundled(bundle))
        assertEquals("1.18.30", bundled(previous))
        assertEquals(setOf(bundle.name, previous.name), bundle.parentFile.list().orEmpty().toSet())
        assertFalse(opened.exists())
        app.destroy()
        eventually("não reabriu") { opened.isFile && opened.readText() == "-n $bundle\n" }
    }

    @Test fun macKeepsTheCurrentBundleWhenSomethingFails() {
        bundle(bundle, "1.18.30")
        val pid = running().pid()
        val bytes = macPack("1.18.31")
        val fresh = File(bundle.parentFile, ".Zaplaud Nativo.novo")
        assertFailsWith<AppReleaseMismatch> { host(mac(pid, codesign = "exit 1")).check(file(bytes), release(bytes)) }
        assertFalse(fresh.exists())
        val wrongVersion = macPack("1.18.32")
        assertFailsWith<AppReleaseMismatch> { host(mac(pid)).check(file(wrongVersion), release(wrongVersion)) }
        assertFalse(fresh.exists())

        val host = host(mac(pid))
        host.check(file(bytes), release(bytes))
        fresh.setWritable(false) // a segunda troca falha: o pacote novo não sai da pasta oculta
        try {
            assertFailsWith<AppInstallException> { runBlocking { host.install(file(bytes), release(bytes)) } }
        } finally {
            fresh.setWritable(true)
        }
        assertEquals("1.18.30", bundled(bundle))
        assertFalse(previous.exists())
    }

    @Test fun installScriptRepeatsAndReplacesTheOldFlatInstall() {
        val home = File(temp, "casa")
        val target = File(home, ".local/opt/zaplaud-kotlin")
        script(File(target, "launch"), "exit 9")
        val old = File(target, "launch").readText()
        val pack = File(temp, "instalar.tar.gz").apply { writeBytes(pack("1.18.31")) }
        repeat(2) {
            command("env", "HOME=$home", "bash", File("../desktop/install-linux.sh").path, pack.path)
            assertEquals("versions/1.18.31", Files.readSymbolicLink(File(target, "current").toPath()).toString())
            assertEquals(listOf("1.18.31"), File(target, "versions").list().orEmpty().toList())
            assertEquals(old, File(target, "launch.anterior").readText())
        }
        command(File(target, "launch").path)
        assertEquals("1.18.31\n", opened.readText())
    }
}
