package br.com.xlinx.habblaud.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopSessionTest {
    @Test fun logoutDoesNotRestoreStaleCookieOrDropOtherServer() {
        val a = "https://a.example"
        val b = "https://b.example"
        val first = SessionCookieStore(a)
        val generation = first.generation()
        val headers = listOf("habblaud_remote=test; Secure; Path=/")
        first.saveFromResponse(a, headers)
        SessionCookieStore(b).saveFromResponse(b, headers)
        assertEquals("habblaud_remote=test", SessionCookieStore(a).requestHeader(a))
        first.clear()
        first.saveFromResponse(a, headers, generation)
        assertNull(SessionCookieStore(a).requestHeader(a))
        assertEquals("habblaud_remote=test", SessionCookieStore(b).requestHeader(b))
        SessionCookieStore(b).clear()
    }
}
