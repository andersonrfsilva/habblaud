package br.com.xlinx.habblaud.data

import kotlinx.cinterop.*
import platform.CoreFoundation.*
import platform.Foundation.*
import platform.Security.*
internal actual class SessionLock actual constructor() {
    private val delegate = NSRecursiveLock()
    actual fun lock() = delegate.lock()
    actual fun unlock() = delegate.unlock()
}

@OptIn(ExperimentalForeignApi::class)
internal actual class SecureSessionStorage actual constructor() {
    // shortcut: build sem assinatura de time (app de iPad rodando no Mac para teste) não tem grupo de chaves (-34018)
    // e o Catalyst não aceita o Chaveiro de arquivo; a sessão vai para um arquivo 0600 em pasta 0700 do usuário.
    // Assinar com time devolve a sessão ao Chaveiro.
    private var noKeychain = false
    private val fallbackDir by lazy {
        (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String) +
            "/br.com.xlinx.zaplaud.ipad"
    }
    private val fallbackFile get() = "$fallbackDir/remote-session"
    private fun fileRead(): String? = NSString.stringWithContentsOfFile(fallbackFile, NSUTF8StringEncoding, null)
    private fun fileWrite(value: String) {
        val files = NSFileManager.defaultManager
        files.createDirectoryAtPath(fallbackDir, true, mapOf(NSFilePosixPermissions to 0x1C0), null)
        files.setAttributes(mapOf(NSFilePosixPermissions to 0x1C0), fallbackDir, null)
        val bytes = (value as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: error("Invalid session encoding")
        check(files.createFileAtPath(fallbackFile, bytes, mapOf(NSFilePosixPermissions to 0x180))) { "Session file save failed" }
        files.setAttributes(mapOf(NSFilePosixPermissions to 0x180), fallbackFile, null)
    }
    private fun <T> query(block: (CFMutableDictionaryRef) -> T): T = memScoped {
        val dictionary = CFDictionaryCreateMutable(null, 0, null, null) ?: error("Could not create Keychain query")
        val service = CFBridgingRetain("br.com.xlinx.habblaud.remote-session")
        val account = CFBridgingRetain("habblaud_remote")
        try {
            CFDictionarySetValue(dictionary, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(dictionary, kSecAttrService, service)
            CFDictionarySetValue(dictionary, kSecAttrAccount, account)
            CFDictionarySetValue(dictionary, kSecAttrSynchronizable, kCFBooleanFalse)
            block(dictionary)
        } finally {
            CFRelease(dictionary)
            if (service != null) CFRelease(service)
            if (account != null) CFRelease(account)
        }
    }
    private fun missing(status: Int) = (status == errSecMissingEntitlement).also { if (it) noKeychain = true }
    actual fun read(): String? = memScoped {
        // Sem time, a gravação devolve -34018, mas a leitura responde "item não encontrado": o arquivo, que só nasce
        // quando o Chaveiro recusou gravar, vale antes do Chaveiro. Sem isso, cada abertura perdia o login.
        if (noKeychain || NSFileManager.defaultManager.fileExistsAtPath(fallbackFile)) {
            noKeychain = true
            return@memScoped fileRead()
        }
        val result = alloc<CFTypeRefVar>()
        val status = query {
            CFDictionarySetValue(it, kSecReturnData, kCFBooleanTrue)
            CFDictionarySetValue(it, kSecMatchLimit, kSecMatchLimitOne)
            SecItemCopyMatching(it, result.ptr)
        }
        if (missing(status)) return@memScoped fileRead()
        if (status == errSecItemNotFound) return@memScoped null
        check(status == errSecSuccess) { "Keychain read failed: $status" }
        val data = CFBridgingRelease(result.value) as NSData
        NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString() ?: error("Invalid Keychain session")
    }
    actual fun write(value: String) {
        if (noKeychain) { fileWrite(value); return }
        val bytes = (value as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: error("Invalid session encoding")
        val retained = CFBridgingRetain(bytes) ?: error("Could not bridge session")
        val attributes = CFDictionaryCreateMutable(null, 0, null, null) ?: error("Could not create Keychain attributes")
        try {
            CFDictionarySetValue(attributes, kSecValueData, retained)
            CFDictionarySetValue(attributes, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
            var status = query { SecItemUpdate(it, attributes) }
            if (status == errSecItemNotFound) status = query {
                CFDictionarySetValue(it, kSecValueData, retained)
                CFDictionarySetValue(it, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
                SecItemAdd(it, null)
            }
            if (missing(status)) { fileWrite(value); return }
            check(status == errSecSuccess) { "Keychain save failed: $status" }
        } finally { CFRelease(attributes); CFRelease(retained) }
    }
    actual fun clear() {
        NSFileManager.defaultManager.removeItemAtPath(fallbackFile, null)
        if (noKeychain) return
        val status = query { SecItemDelete(it) }
        if (missing(status)) return
        check(status == errSecSuccess || status == errSecItemNotFound) { "Keychain delete failed: $status" }
    }
}
