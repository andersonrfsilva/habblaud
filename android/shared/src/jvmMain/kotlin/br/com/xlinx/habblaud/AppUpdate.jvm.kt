package br.com.xlinx.habblaud

import androidx.compose.runtime.LaunchedEffect
import br.com.xlinx.habblaud.data.dataDir
import br.com.xlinx.habblaud.data.settingsNode
import br.com.xlinx.habblaud.resources.Res
import br.com.xlinx.habblaud.resources.update_folder_error
import br.com.xlinx.habblaud.resources.update_restart
import br.com.xlinx.habblaud.resources.update_restart_ready
import br.com.xlinx.habblaud.resources.update_swap_error
import br.com.xlinx.habblaud.resources.update_translocated_error
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.SignatureException
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

// Par de ~/.config/habblaud/zaplaud-desktop.pem. scripts/publicar-zaplaud-desktop.sh lê esta linha para reconferir o pacote.
private const val UPDATE_KEY = "MCowBQYDK2VwAyEAGJwbodBDuQUHtm8ciLvxWQ2QeNDRVoSEeipIsHbRmgU="
private const val SIGNATURE_BYTES = 64
private const val HELPER_START_NS = 10_000_000_000L
private const val CHECK_TICK_MS = 30 * 60 * 1000L

internal fun updateKey(base64: String = UPDATE_KEY): PublicKey =
    KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(base64)))

/** Copia para [target] o pacote sem a assinatura do fim; lança [AppReleaseMismatch] se ela não for de [app] e [version]. */
internal fun openSignedPackage(file: File, app: String, version: String, key: PublicKey, target: File) {
    var left = file.length() - SIGNATURE_BYTES
    if (left <= 0) throw AppReleaseMismatch()
    val digest = MessageDigest.getInstance("SHA-256")
    val signature = file.inputStream().use { input ->
        target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (left > 0) {
                val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count < 0) throw AppReleaseMismatch()
                digest.update(buffer, 0, count)
                output.write(buffer, 0, count)
                left -= count
            }
        }
        input.readBytes()
    }
    val valid = try {
        Signature.getInstance("Ed25519").run {
            initVerify(key)
            update("$app\n$version\n${digest.hex()}\n".encodeToByteArray())
            verify(signature)
        }
    } catch (_: SignatureException) {
        false
    }
    if (!valid) throw AppReleaseMismatch()
}

/** Onde o app está instalado e como uma versão entra no lugar da outra. */
internal interface DesktopInstall {
    fun requireWritable()

    /** Extrai e confere o pacote já verificado, sem tocar na versão em uso. */
    fun unpack(pack: File, version: String)

    /** Põe [version] no lugar e lança o auxiliar que reabre o app; se algo falhar, a versão atual volta. */
    fun swap(version: String)
}

internal class DesktopUpdateHost(
    override val app: String,
    override val extension: String,
    override val installedVersion: String,
    private val install: DesktopInstall,
    override val directory: File = dataDir.resolve("updates").toFile(),
    private val key: PublicKey = updateKey(),
    private val quit: () -> Unit,
) : AppUpdateHost {
    override var dismissedVersion: String?
        get() = settingsNode.get("update_dismissed", null)
        set(value) = settingsNode.put("update_dismissed", value.orEmpty())
    override val installsAfterDownload = false
    override val readyText = Res.string.update_restart_ready
    override val installLabel = Res.string.update_restart

    override fun check(file: File, release: AppRelease) = visibleErrors {
        install.requireWritable()
        val pack = File(directory, "conferido.$extension")
        try {
            openSignedPackage(file, app, release.version, key, pack)
            install.unpack(pack, release.version)
        } catch (e: AppReleaseMismatch) {
            directory.deleteRecursively()
            throw e
        } finally {
            pack.delete()
        }
    }

    // Trocada a versão, o app tem de sair: o auxiliar já espera por isso.
    override suspend fun install(file: File, release: AppRelease) = withContext(NonCancellable) {
        withContext(Dispatchers.IO) { visibleErrors { install.swap(release.version) } }
        quit()
    }

    private fun visibleErrors(block: () -> Unit) = try {
        block()
    } catch (e: AppReleaseMismatch) {
        throw e
    } catch (e: AppInstallException) {
        throw e
    } catch (e: IOException) {
        throw AppInstallException(Res.string.update_swap_error, e)
    }
}

// Avisa que começou, solta a saída e espera o app ($1) sair, por até 60 s.
private val WAIT_FOR_EXIT = """
    echo pronto
    exec </dev/null >/dev/null 2>&1
    n=0
    while [ $((n += 1)) -le 300 ] && kill -0 "$1"; do sleep 0.2; done
""".trimIndent()

// $2 = pasta da instalação; $3 = versão que estava em uso.
private val LINUX_HELPER = WAIT_FOR_EXIT + "\n" + """
    start=$(date +%s)
    "$2/current/launch" && exit
    [ $(($(date +%s) - start)) -lt 10 ] || exit
    ln -sfn "versions/$3" "$2/.current-anterior"
    mv -Tf "$2/.current-anterior" "$2/current"
    exec "$2/current/launch"
""".trimIndent()

// $2 = comando que abre; $3 = o .app.
private val MAC_HELPER = "trap '' HUP\n" + WAIT_FOR_EXIT + "\n" + """exec "$2" -n "$3""""

// Um app aberto por unidade do systemd leva os filhos junto ao sair; o escopo próprio salva o auxiliar.
private val LINUX_LAUNCHERS = listOf(listOf("systemd-run", "--user", "--scope", "--collect", "--quiet"), listOf("setsid"))

/** Lança o auxiliar pelo primeiro dos [launchers] que funcionar; true só depois de ele dizer que começou. */
private fun startHelper(launchers: List<List<String>>, script: String, vararg arguments: String): Boolean =
    launchers.any { launcher ->
        try {
            val process = ProcessBuilder(launcher + listOf("sh", "-c", script, "zaplaud-atualizador") + arguments)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .apply { environment().remove("LD_LIBRARY_PATH") }
                .start()
            val deadline = System.nanoTime() + HELPER_START_NS
            while (process.inputStream.available() == 0 && process.isAlive && System.nanoTime() < deadline) Thread.sleep(20)
            (process.inputStream.available() > 0).also { started -> if (!started) process.destroy() }
        } catch (_: IOException) {
            false
        }
    }

private fun runs(vararg command: String): Boolean = ProcessBuilder(*command)
    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0

private fun declares(file: File, version: String) = file.isFile && file.readText().trim() == version

private fun File.remove() {
    if (!deleteRecursively()) throw IOException("Não foi possível apagar $this")
}

private fun File.moveTo(target: File) {
    Files.move(toPath(), target.toPath(), ATOMIC_MOVE)
}

/** `<root>/versions/<v>/`, com `<root>/current` apontando para a versão que abre. */
internal class LinuxInstall(
    private val root: File,
    private val running: String,
    private val launchers: List<List<String>> = LINUX_LAUNCHERS,
    private val pid: Long = ProcessHandle.current().pid(),
) : DesktopInstall {
    private val versions = File(root, "versions")
    private val current = File(root, "current").toPath()

    override fun requireWritable() {
        if (!Files.isWritable(root.toPath()) || !Files.isWritable(versions.toPath())) {
            throw AppInstallException(Res.string.update_folder_error)
        }
    }

    override fun unpack(pack: File, version: String) {
        val fresh = File(versions, ".novo-$version")
        fresh.remove()
        try {
            Files.createDirectory(fresh.toPath())
            if (!runs("tar", "-xzf", pack.path, "-C", fresh.path) || !declares(File(fresh, "VERSION"), version) ||
                !File(fresh, "zaplaud").canExecute() || !File(fresh, "launch").canExecute()
            ) throw AppReleaseMismatch()
            val target = File(versions, version)
            target.remove()
            fresh.moveTo(target)
        } finally {
            fresh.deleteRecursively()
        }
    }

    override fun swap(version: String) {
        val before = Files.readSymbolicLink(current)
        point(Path.of("versions", version))
        if (!startHelper(launchers, LINUX_HELPER, pid.toString(), root.path, running)) {
            point(before)
            throw AppInstallException(Res.string.update_swap_error)
        }
        versions.listFiles().orEmpty().filter { it.name != running && it.name != version }.forEach { it.deleteRecursively() }
    }

    private fun point(target: Path) {
        val link = File(root, ".current-novo").toPath()
        Files.deleteIfExists(link)
        Files.createSymbolicLink(link, target)
        Files.move(link, current, ATOMIC_MOVE)
    }
}

/** Troca o `.app` inteiro; o anterior fica oculto ao lado. */
internal class MacInstall(
    private val app: File,
    private val ditto: String = "/usr/bin/ditto",
    private val codesign: String = "/usr/bin/codesign",
    private val open: String = "/usr/bin/open",
    private val pid: Long = ProcessHandle.current().pid(),
) : DesktopInstall {
    private val folder: File = app.absoluteFile.parentFile
    private val fresh = File(folder, ".${app.nameWithoutExtension}.novo")
    private val previous = File(folder, ".${app.nameWithoutExtension}.previous.app")

    override fun requireWritable() {
        if ("/AppTranslocation/" in app.path) throw AppInstallException(Res.string.update_translocated_error)
        if (!Files.isWritable(folder.toPath())) throw AppInstallException(Res.string.update_folder_error)
    }

    override fun unpack(pack: File, version: String) {
        fresh.remove()
        try {
            Files.createDirectory(fresh.toPath())
            if (!runs(ditto, "-x", "-k", pack.path, fresh.path)) throw AppReleaseMismatch()
            val bundle = bundle() ?: throw AppReleaseMismatch()
            if (!declares(File(bundle, "Contents/Resources/VERSION"), version) ||
                !runs(codesign, "--verify", "--deep", bundle.path)
            ) throw AppReleaseMismatch()
        } catch (e: IOException) {
            fresh.deleteRecursively()
            throw e
        }
    }

    override fun swap(version: String) {
        val bundle = bundle() ?: throw AppInstallException(Res.string.update_swap_error)
        previous.remove()
        app.moveTo(previous)
        try {
            bundle.moveTo(app)
            if (!startHelper(listOf(emptyList()), MAC_HELPER, pid.toString(), open, app.path)) {
                app.moveTo(bundle)
                throw AppInstallException(Res.string.update_swap_error)
            }
        } catch (e: IOException) {
            previous.moveTo(app)
            throw e
        }
        fresh.deleteRecursively()
    }

    private fun bundle(): File? = fresh.listFiles().orEmpty().singleOrNull { it.name.endsWith(".app") }
}

/** Atualização do desktop empacotado; `null` quando o lançador não informa versão e pasta (`:desktop:run`). */
fun desktopAppUpdateUi(quit: () -> Unit): AppUpdateUi? {
    val version = System.getProperty("zaplaud.version").orEmpty()
    val path = System.getProperty("zaplaud.install").orEmpty()
    if (version.isEmpty() || path.isEmpty()) return null
    val host = if (System.getProperty("os.name").startsWith("Mac")) {
        DesktopUpdateHost("zaplaud-macos-arm64", "zip", version, MacInstall(File(path)), quit = quit)
    } else {
        DesktopUpdateHost("zaplaud-linux-x64", "tar.gz", version, LinuxInstall(File(path), version), quit = quit)
    }
    val update = AppUpdate(host)
    val ui = appUpdateUi(update)
    return AppUpdateUi(settings = ui.settings, prompt = {
        // O intervalo de 6 h é do AppUpdate; o passo curto só evita perder a vez e repete a consulta que falhou.
        LaunchedEffect(update) {
            while (true) {
                update.check(manual = false)
                delay(CHECK_TICK_MS)
            }
        }
        ui.prompt()
    })
}
