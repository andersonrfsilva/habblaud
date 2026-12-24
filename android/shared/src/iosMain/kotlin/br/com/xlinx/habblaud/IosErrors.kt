@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.privateDirectory
import br.com.xlinx.habblaud.data.privateRead
import br.com.xlinx.habblaud.data.protectedWrite
import platform.Foundation.NSFileManager
import platform.UIKit.UIAlertAction
import platform.UIKit.UIAlertActionStyleCancel
import platform.UIKit.UIAlertActionStyleDefault
import platform.UIKit.UIAlertController
import platform.UIKit.UIAlertControllerStyleAlert
import platform.UIKit.UIApplication
import platform.UIKit.UIPasteboard
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import kotlin.concurrent.AtomicInt

private val reportPath get() = "$privateDirectory/ultimo-erro.txt"

private val kotlinFrame = Regex("""(kfun:\S+).*?(?:\((?:.*/)?([^/:()]+:\d+)(?::\d+)?\))?$""")
private val nativeFrame = Regex("""^\d+\s+(\S+)\s+0x[0-9a-fA-F]+\s+(\S+)""")

// Mensagens de exceção podem conter URLs, cookies ou texto do usuário. Guarda só tipos e pontos de chamada.
internal fun iosDiagnostic(error: Throwable) = buildString {
    for (cause in generateSequence(error) { it.cause }.take(6)) {
        appendLine(cause::class.qualifiedName ?: "Throwable")
        for (frame in cause.getStackTrace().take(40)) {
            val line = kotlinFrame.find(frame)?.let { m -> m.groupValues[1] + (m.groupValues[2].takeIf(String::isNotEmpty)?.let { ":$it" } ?: "") }
                ?: nativeFrame.find(frame)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
                ?: continue
            appendLine("  $line")
        }
    }
}

private val attempts = AtomicInt(0)

/** Registra falhas não tratadas para o usuário copiar o diagnóstico, como o desktop faz. */
internal fun installIosErrorReporting() {
    var previous: ReportUnhandledExceptionHook? = null
    previous = setUnhandledExceptionHook { error ->
        runCatching { protectedWrite(reportPath, iosDiagnostic(error)) }
        previous?.invoke(error)
    }
    val report = runCatching { privateRead(reportPath) }.getOrNull()?.takeIf(String::isNotBlank) ?: return
    attempts.value = 0
    presentReport(report)
}

// A janela ainda não existe enquanto o MainViewController é criado; tenta de novo por alguns segundos.
private fun presentReport(report: String) {
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 500_000_000L), dispatch_get_main_queue()) {
        var presenter = UIApplication.sharedApplication.keyWindow?.rootViewController
        while (presenter?.presentedViewController != null) presenter = presenter.presentedViewController
        if (presenter == null) {
            if (attempts.incrementAndGet() < 20) presentReport(report)
            return@dispatch_after
        }
        fun discard() { NSFileManager.defaultManager.removeItemAtPath(reportPath, null) }
        val alert = UIAlertController.alertControllerWithTitle(
            "O Zaplaud fechou com um erro",
            "Na última execução o aplicativo encerrou inesperadamente. O diagnóstico contém só tipos de erro e pontos do código, sem mensagens nem dados da conversa.\n\n$report",
            UIAlertControllerStyleAlert,
        )
        alert.addAction(UIAlertAction.actionWithTitle("Copiar diagnóstico", UIAlertActionStyleDefault) { _ ->
            UIPasteboard.generalPasteboard.string = report
            discard()
        })
        alert.addAction(UIAlertAction.actionWithTitle("Descartar", UIAlertActionStyleCancel) { _ -> discard() })
        presenter.presentViewController(alert, true, null)
    }
}
