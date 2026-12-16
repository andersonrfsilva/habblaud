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
    // App de iPad no Mac sem assinatura de time não tem grupo de chaves (-34018); lá vale o Chaveiro de arquivo do macOS.
    private var fileKeychain = false
    private inline fun secure(operation: () -> Int): Int {
        val status = operation()
        if (status != errSecMissingEntitlement || fileKeychain) return status
        fileKeychain = true
        return operation()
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
            if (fileKeychain) CFDictionarySetValue(dictionary, kSecUseDataProtectionKeychain, kCFBooleanFalse)
            block(dictionary)
        } finally {
            CFRelease(dictionary)
            if (service != null) CFRelease(service)
            if (account != null) CFRelease(account)
        }
    }
    actual fun read(): String? = memScoped {
        val result = alloc<CFTypeRefVar>()
        val status = secure {
            query {
                CFDictionarySetValue(it, kSecReturnData, kCFBooleanTrue)
                CFDictionarySetValue(it, kSecMatchLimit, kSecMatchLimitOne)
                SecItemCopyMatching(it, result.ptr)
            }
        }
        if (status == errSecItemNotFound) return@memScoped null
        check(status == errSecSuccess) { "Keychain read failed: $status" }
        val data = CFBridgingRelease(result.value) as NSData
        NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString() ?: error("Invalid Keychain session")
    }
    actual fun write(value: String) {
        val bytes = (value as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: error("Invalid session encoding")
        val retained = CFBridgingRetain(bytes) ?: error("Could not bridge session")
        val attributes = CFDictionaryCreateMutable(null, 0, null, null) ?: error("Could not create Keychain attributes")
        try {
            CFDictionarySetValue(attributes, kSecValueData, retained)
            CFDictionarySetValue(attributes, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
            val status = secure {
                // kSecAttrAccessible só existe no Chaveiro de proteção de dados.
                if (fileKeychain) CFDictionaryRemoveValue(attributes, kSecAttrAccessible)
                val updated = query { SecItemUpdate(it, attributes) }
                if (updated != errSecItemNotFound) updated else query {
                    CFDictionarySetValue(it, kSecValueData, retained)
                    if (!fileKeychain) CFDictionarySetValue(it, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
                    SecItemAdd(it, null)
                }
            }
            check(status == errSecSuccess) { "Keychain save failed: $status" }
        } finally { CFRelease(attributes); CFRelease(retained) }
    }
    actual fun clear() {
        val status = secure { query { SecItemDelete(it) } }
        check(status == errSecSuccess || status == errSecItemNotFound) { "Keychain delete failed: $status" }
    }
}
