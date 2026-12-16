package br.com.xlinx.habblaud.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MacSessionCookieTest {
    @Test
    fun writeCommandEncodesTheCookieAsOneToken() {
        val cookie = "sid=um; outro=\"dois cafés\"\n"
        val command = MacKeychainAction.WRITE.command(cookie)
        val args = "-s br.com.xlinx.zaplaud.kotlin -a remote-session"
        val prefix = "add-generic-password -U $args -l \"Zaplaud Kotlin\" -w "
        assertTrue(command.startsWith(prefix))
        val value = command.removePrefix(prefix)
        assertTrue(value.matches(Regex("b64:[A-Za-z0-9+/]+={0,2}")))
        assertEquals(cookie, decodeKeychainCookie(value))
    }

    @Test
    fun acceptsExistingJvmKeychainValues() {
        val legacy = """{"origin":"https://example.com","cookie":"sid=one; Path=/"}"""
        assertEquals(legacy, decodeKeychainCookie(legacy))
    }
}
