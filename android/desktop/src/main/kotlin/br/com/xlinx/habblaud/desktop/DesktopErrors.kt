package br.com.xlinx.habblaud.desktop

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.event.WindowEvent
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JButton
import javax.swing.JOptionPane
import javax.swing.JScrollPane
import javax.swing.JTextArea

// Exception messages can contain URLs, cookies or user input. Keep only types and call sites.
internal fun diagnostic(error: Throwable) = buildString {
    for (cause in generateSequence(error) { it.cause }.take(6)) {
        appendLine(cause.javaClass.name)
        for (frame in cause.stackTrace.take(40)) {
            appendLine("  ${frame.className}.${frame.methodName}:${frame.lineNumber}")
        }
    }
}

private val reporting = AtomicBoolean()

@OptIn(ExperimentalComposeUiApi::class)
internal val desktopErrors = WindowExceptionHandlerFactory { window ->
    WindowExceptionHandler { error ->
        if (reporting.compareAndSet(false, true)) EventQueue.invokeLater {
            try {
                val report = diagnostic(error)
                val file = Path.of(System.getProperty("user.home"), ".zaplaud-kotlin", "ultimo-erro.txt")
                val status = try {
                    Files.createDirectories(file.parent)
                    Files.writeString(file, report)
                    "Diagnóstico salvo em $file"
                } catch (_: IOException) {
                    "Não foi possível salvar o diagnóstico. Copie os detalhes abaixo."
                }
                val text = JTextArea("O Zaplaud encontrou um erro e precisa fechar.\nReabra pelo menu para tentar novamente.\n\n$status\n\n$report").apply {
                    isEditable = false
                    lineWrap = true
                    wrapStyleWord = true
                    font = font.deriveFont(16f)
                    caretPosition = 0
                    accessibleContext.accessibleName = "Diagnóstico do Zaplaud"
                }
                val copy = JButton("Copiar diagnóstico").apply {
                    addActionListener {
                        text.selectAll()
                        text.copy()
                        text.requestFocusInWindow()
                    }
                }
                val bounds = window.graphicsConfiguration.bounds
                val scroll = JScrollPane(text).apply {
                    preferredSize = Dimension(minOf(620, bounds.width - 120), minOf(360, bounds.height - 160))
                }
                JOptionPane.showOptionDialog(window, scroll, "Erro no Zaplaud Kotlin",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.ERROR_MESSAGE, null, arrayOf(copy, "Fechar"), "Fechar")
            } finally {
                window.dispatchEvent(WindowEvent(window, WindowEvent.WINDOW_CLOSING))
                reporting.set(false)
            }
        }
    }
}
