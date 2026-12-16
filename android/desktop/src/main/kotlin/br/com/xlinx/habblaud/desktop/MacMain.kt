package br.com.xlinx.habblaud.desktop

import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Entrada do executável nativo do macOS. O Cocoa exige o run loop do AppKit na thread principal; o `libjli` da JVM
 * faz isso sozinho, o Native Image não (oracle/graal#13994). A principal fica no laço do AWT e o app roda ao lado.
 */
object MacMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val toolkit = Class.forName("sun.lwawt.macosx.LWCToolkit", false, ClassLoader.getSystemClassLoader())
        val create = toolkit.getDeclaredMethod("createAWTRunLoopMediator").apply { isAccessible = true }
        val run = toolkit.getDeclaredMethod("doAWTRunLoop", Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        thread(name = "Zaplaud") {
            try {
                main()
                exitProcess(0)
            } catch (e: Throwable) {
                e.printStackTrace()
                exitProcess(1)
            }
        }
        while (true) run.invoke(null, create.invoke(null), true)
    }
}
