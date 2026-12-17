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
    // e o Catalyst não aceita o Chaveiro de arquivo; a sessão fica só na memória. Assinar com time remove isso.
    private var noKeychain = false
    private var memory: String? = null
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
        if (noKeychain) return@memScoped memory
        val result = alloc<CFTypeRefVar>()
        val status = query {
            CFDictionarySetValue(it, kSecReturnData, kCFBooleanTrue)
            CFDictionarySetValue(it, kSecMatchLimit, kSecMatchLimitOne)
            SecItemCopyMatching(it, result.ptr)
        }
        if (missing(status)) return@memScoped memory
        if (status == errSecItemNotFound) return@memScoped null
        check(status == errSecSuccess) { "Keychain read failed: $status" }
        val data = CFBridgingRelease(result.value) as NSData
        NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString() ?: error("Invalid Keychain session")
    }
    actual fun write(value: String) {
        if (noKeychain) { memory = value; return }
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
            if (missing(status)) { memory = value; return }
            check(status == errSecSuccess) { "Keychain save failed: $status" }
        } finally { CFRelease(attributes); CFRelease(retained) }
    }
    actual fun clear() {
        memory = null
        if (noKeychain) return
        val status = query { SecItemDelete(it) }
        if (missing(status)) return
        check(status == errSecSuccess || status == errSecItemNotFound) { "Keychain delete failed: $status" }
    }
}
