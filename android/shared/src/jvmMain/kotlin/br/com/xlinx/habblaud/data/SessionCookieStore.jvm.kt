package br.com.xlinx.habblaud.data

import com.github.javakeyring.Keyring
import java.util.Base64
import java.util.concurrent.locks.ReentrantLock

private const val SERVICE = "br.com.xlinx.zaplaud.kotlin"
private const val ACCOUNT = "remote-session"
private const val KEYCHAIN_PREFIX = "b64:"

internal fun encodeKeychainCookie(value: String): String =
    KEYCHAIN_PREFIX + Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

internal fun decodeKeychainCookie(value: String): String =
    if (value.startsWith(KEYCHAIN_PREFIX)) {
        Base64.getDecoder().decode(value.removePrefix(KEYCHAIN_PREFIX)).toString(Charsets.UTF_8)
    } else value

internal enum class MacKeychainAction {
    READ, WRITE, CLEAR;

    fun command(value: String? = null): String = when (this) {
        READ -> "find-generic-password -s $SERVICE -a $ACCOUNT -w"
        WRITE -> "add-generic-password -U -s $SERVICE -a $ACCOUNT -l \"Zaplaud Kotlin\" -w " +
            encodeKeychainCookie(requireNotNull(value))
        CLEAR -> "delete-generic-password -s $SERVICE -a $ACCOUNT"
    }
}

internal actual class SessionLock actual constructor() {
    private val lock = ReentrantLock()
    actual fun lock() = lock.lock()
    actual fun unlock() = lock.unlock()
}

internal actual class SecureSessionStorage actual constructor() {
    private companion object {
        val memoryOnly = System.getProperty("zaplaud.keyring") == "memory"
        val linux = System.getProperty("os.name") == "Linux"
        val macNative = System.getProperty("os.name").startsWith("Mac") &&
            System.getProperty("org.graalvm.nativeimage.imagecode") != null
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

    // One command per process: security -i returns its status when stdin closes.
    private fun macKeychain(action: MacKeychainAction, value: String? = null): String? {
        val command = action.command(value)
        val process = ProcessBuilder("/usr/bin/security", "-i").redirectErrorStream(true).start()
        process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write("$command\n") }
        val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val status = process.waitFor()
        if (action != MacKeychainAction.WRITE &&
            (status == 44 || (status != 0 && output.contains("could not be found")))) return null
        check(status == 0) { "Chaveiro do macOS: $action ($status)" }
        return if (action == MacKeychainAction.READ) decodeKeychainCookie(output.removeSuffix("\n")) else null
    }

    actual fun read(): String? = when {
        memoryOnly -> memory
        linux -> secret("lookup")
        macNative -> macKeychain(MacKeychainAction.READ)
        else -> try { keyring.getPassword(SERVICE, ACCOUNT) } catch (_: com.github.javakeyring.PasswordAccessException) { null }
    }

    actual fun write(value: String) {
        when {
            memoryOnly -> memory = value
            linux -> secret("store", value)
            macNative -> macKeychain(MacKeychainAction.WRITE, value)
            else -> keyring.setPassword(SERVICE, ACCOUNT, value)
        }
    }

    actual fun clear() {
        when {
            memoryOnly -> memory = null
            linux -> secret("clear")
            macNative -> macKeychain(MacKeychainAction.CLEAR)
            else -> keyring.deletePassword(SERVICE, ACCOUNT)
        }
    }
}
