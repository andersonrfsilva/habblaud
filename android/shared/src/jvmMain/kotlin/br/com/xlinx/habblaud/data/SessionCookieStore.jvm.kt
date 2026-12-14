package br.com.xlinx.habblaud.data

import com.github.javakeyring.Keyring
import java.util.concurrent.locks.ReentrantLock

internal actual class SessionLock actual constructor() {
    private val lock = ReentrantLock()
    actual fun lock() = lock.lock()
    actual fun unlock() = lock.unlock()
}

internal actual class SecureSessionStorage actual constructor() {
    private companion object {
        const val SERVICE = "br.com.xlinx.zaplaud.kotlin"
        const val ACCOUNT = "remote-session"
        val memoryOnly = System.getProperty("zaplaud.keyring") == "memory"
        val linux = System.getProperty("os.name") == "Linux"
        val keyring by lazy { Keyring.create() }
        var memory: String? = null
    }

    // Secret Service via stdin: never pass cookies in command arguments or through JNA in Native Image.
    private fun secret(action: String, value: String? = null): String? {
        val args = mutableListOf("/usr/bin/secret-tool", action)
        if (value != null) args.add("--label=Zaplaud Kotlin")
        args.addAll(listOf("service", SERVICE, "account", ACCOUNT))
        val process = ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        process.outputStream.bufferedWriter(Charsets.UTF_8).use { if (value != null) it.write(value) }
        val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val status = process.waitFor()
        if (status == 1 && action != "store" && output.isEmpty()) return null
        check(status == 0) { "Secret Service: $action ($status)" }
        return output.trimEnd('\n')
    }

    actual fun read(): String? = when {
        memoryOnly -> memory
        linux -> secret("lookup")
        else -> try { keyring.getPassword(SERVICE, ACCOUNT) } catch (_: com.github.javakeyring.PasswordAccessException) { null }
    }

    actual fun write(value: String) {
        when {
            memoryOnly -> memory = value
            linux -> secret("store", value)
            else -> keyring.setPassword(SERVICE, ACCOUNT, value)
        }
    }

    actual fun clear() {
        when {
            memoryOnly -> memory = null
            linux -> secret("clear")
            else -> keyring.deletePassword(SERVICE, ACCOUNT)
        }
    }
}
