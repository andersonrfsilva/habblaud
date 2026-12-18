@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable
import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import br.com.xlinx.habblaud.data.fileProtection
import platform.Foundation.*
import platform.UIKit.*

@Composable
actual fun DownloadPermissionGate(content: @Composable (allowed: Boolean, request: (onResult: (Boolean) -> Unit) -> Unit) -> Unit) = content(true) { it(true) }
/** Mac (Catalyst ou app iPad no Mac): baixa em ~/Downloads e abre no app padrão, como no Linux. */
private val runsOnMac: Boolean = NSProcessInfo.processInfo.let { it.macCatalystApp || it.iOSAppOnMac }
actual val canShowDownloadFolder: Boolean get() = runsOnMac
actual val openDownloadIsShare: Boolean get() = !runsOnMac

private fun appDownloadDirectory(): String {
    val directory = "${NSHomeDirectory()}/Documents/Downloads"
    check(NSFileManager.defaultManager.createDirectoryAtPath(directory, true, mapOf(NSFileProtectionKey to fileProtection), null)) { "Não foi possível criar a pasta Downloads." }
    return directory
}

/** ~/Downloads do usuário no Mac; null se indisponível (sandbox, permissão), e aí vale a pasta do app. */
private fun macDownloadDirectory(): String? {
    if (!runsOnMac) return null
    val url = NSFileManager.defaultManager.URLsForDirectory(NSDownloadsDirectory, NSUserDomainMask).firstOrNull() as? NSURL ?: return null
    val path = url.path ?: return null
    if (!NSFileManager.defaultManager.createDirectoryAtPath(path, true, null, null)) return null
    return path.takeIf { NSFileManager.defaultManager.isWritableFileAtPath(it) }
}

actual suspend fun createDownload(name: String): DownloadTarget {
    var target: IosDownloadTarget? = null
    try {
        return withContext(Dispatchers.IO) {
            val name = sanitizedDownloadName(name)
            val created = macDownloadDirectory()?.let { runCatching { IosDownloadTarget(it, name) }.getOrNull() }
                ?: IosDownloadTarget(appDownloadDirectory(), name)
            created.also { target = it }
        }
    } catch (error: Throwable) { withContext(NonCancellable + Dispatchers.IO) { target?.abort() }; throw error }
}

private class IosDownloadTarget(private val directory: String, private val name: String) : DownloadTarget {
    private val temporary = "$directory/.zaplaud-${NSUUID().UUIDString}.part"
    private val output: NSOutputStream
    private var finished = false
    init {
        check(NSFileManager.defaultManager.createFileAtPath(temporary, null, mapOf(NSFileProtectionKey to fileProtection))) { "Não foi possível criar o download." }
        try {
            output = NSOutputStream.outputStreamToFileAtPath(temporary, false) ?: error("Não foi possível abrir o download.")
            output.open()
            check(output.streamError == null) { "Não foi possível abrir o download: ${output.streamError}" }
        } catch (error: Throwable) { NSFileManager.defaultManager.removeItemAtPath(temporary, null); throw error }
    }
    override suspend fun write(bytes: ByteArray, count: Int) {
        try {
            withContext(Dispatchers.IO) {
                check(!finished)
                require(count in 0..bytes.size)
                if (count > 0) bytes.usePinned { pinned ->
                    var offset = 0
                    while (offset < count) {
                        currentCoroutineContext().ensureActive()
                        val written = output.write(pinned.addressOf(offset).reinterpret(), (count - offset).toULong())
                        check(written > 0) { "Não foi possível salvar o download: ${output.streamError}" }
                        offset += written.toInt()
                    }
                }
            }
        } catch (error: Throwable) { withContext(NonCancellable + Dispatchers.IO) { abort() }; throw error }
    }
    override suspend fun complete(): SavedDownload {
        var published: String? = null
        try {
            return withContext(Dispatchers.IO) {
                check(!finished)
                check(output.streamError == null) { "Não foi possível salvar o download: ${output.streamError}" }
                output.close()
                var index = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val destination = "$directory/${numberedDownloadName(name, index++)}"
                    // O gerenciador recusa destinos existentes; nunca substitui um download anterior.
                    if (NSFileManager.defaultManager.moveItemAtPath(temporary, destination, null)) {
                        published = destination
                        break
                    }
                    check(NSFileManager.defaultManager.fileExistsAtPath(destination)) { "Não foi possível concluir o download." }
                }
                finished = true
                val path = requireNotNull(published)
                SavedDownload(NSURL.fileURLWithPath(path).absoluteString!!, path.substringAfterLast('/'))
            }
        } catch (error: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) {
                published?.let { NSFileManager.defaultManager.removeItemAtPath(it, null) }
                abort()
            }
            throw error
        }
    }
    override fun abort() {
        if (finished) return
        finished = true
        output.close()
        NSFileManager.defaultManager.removeItemAtPath(temporary, null)
    }
}

actual fun openDownload(file: SavedDownload) {
    check(NSThread.isMainThread) { "Abra o download na thread principal." }
    val url = NSURL.URLWithString(file.location) ?: error("Download indisponível.")
    // No Mac, URL de arquivo abre no app padrão; se o sistema recusar, cai no compartilhamento.
    if (runsOnMac) {
        UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>()) { opened -> if (!opened) shareDownload(url) }
        return
    }
    shareDownload(url)
}

private fun shareDownload(url: NSURL) {
    var presenter = UIApplication.sharedApplication.keyWindow?.rootViewController ?: error("Nenhuma janela disponível.")
    while (presenter.presentedViewController != null) presenter = requireNotNull(presenter.presentedViewController)
    val sheet = UIActivityViewController(activityItems = listOf(url), applicationActivities = null)
    sheet.popoverPresentationController?.let { it.sourceView = presenter.view; it.sourceRect = presenter.view.bounds }
    presenter.presentViewController(sheet, animated = true, completion = null)
}
actual fun showDownloadFolder(file: SavedDownload) {
    check(runsOnMac) { "A pasta Downloads não pode ser aberta nesta plataforma." }
    val folder = NSURL.URLWithString(file.location)?.URLByDeletingLastPathComponent ?: error("Download indisponível.")
    // URL de pasta abre no Finder (Catalyst não expõe "selecionar arquivo" do NSWorkspace).
    UIApplication.sharedApplication.openURL(folder, emptyMap<Any?, Any>(), null)
}
