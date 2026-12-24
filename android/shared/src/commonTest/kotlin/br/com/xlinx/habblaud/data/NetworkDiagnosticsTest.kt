package br.com.xlinx.habblaud.data

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkDiagnosticsTest {
    @BeforeTest fun setUp() {
        NetworkDiagnostics.clear()
    }

    @AfterTest fun tearDown() {
        NetworkDiagnostics.clear()
    }

    @Test fun capsRingBufferAt200EntriesDroppingOldest() {
        for (i in 1L..250L) {
            NetworkDiagnostics.record(
                stream = "reader",
                event = "reconnecting",
                status = 503,
                backoffMs = i * 10,
                timestampMs = i,
            )
        }
        val entries = NetworkDiagnostics.snapshot()
        assertEquals(200, entries.size)
        assertEquals(51L, entries.first().timestampMs)
        assertEquals(250L, entries.last().timestampMs)
        assertEquals(200, NetworkDiagnostics.format().lines().size)
    }

    @Test fun formatIncludesStructuredFields() {
        NetworkDiagnostics.record(
            stream = "terminal",
            event = "failure",
            status = 502,
            errorType = "SSEClientException",
            backoffMs = 4000L,
            timestampMs = 1_700_000_000_000L,
        )
        val output = NetworkDiagnostics.format()
        assertTrue(output.contains("1700000000000"))
        assertTrue(output.contains("stream=terminal"))
        assertTrue(output.contains("event=failure"))
        assertTrue(output.contains("status=502"))
        assertTrue(output.contains("errorType=SSEClientException"))
        assertTrue(output.contains("backoffMs=4000"))
    }

    @Test fun sanitizesFreeTextUrlsAndMessages() {
        NetworkDiagnostics.record(
            stream = "https://secret.example/api/stream?token=abc",
            event = "cookie=session123",
            status = 500,
            errorType = "ConnectException: https://secret.example/path?token=xyz",
            backoffMs = -50L,
            timestampMs = 42L,
        )
        val entry = NetworkDiagnostics.snapshot().single()
        assertEquals("unknown", entry.stream)
        assertEquals("unknown", entry.event)
        assertNull(entry.errorType)
        assertEquals(0L, entry.backoffMs)

        val output = NetworkDiagnostics.format()
        assertFalse(output.contains("secret.example"))
        assertFalse(output.contains("token="))
        assertFalse(output.contains("session123"))
        assertFalse(output.contains("ConnectException"))
        assertTrue(output.contains("stream=unknown"))
        assertTrue(output.contains("event=unknown"))
        assertFalse(output.contains("errorType="))
    }

    @Test fun classifiesStreamLabelsWithoutStoringPaths() {
        assertEquals("reader", streamLabelForPath("/api/stream?view=reader"))
        assertEquals("alerts", streamLabelForPath("/api/stream?view=alerts"))
        assertEquals("terminal", streamLabelForPath("/api/agents/agent-1/terminal?after=abc"))
        assertEquals("terminal", streamLabelForPath("/api/sessions/acc/s1/terminal"))
        assertEquals("http", streamLabelForPath("/api/access"))
    }

    @Test fun clearEmptiesBuffer() {
        NetworkDiagnostics.record(stream = "http", event = "timeout", timestampMs = 1L)
        assertEquals(1, NetworkDiagnostics.snapshot().size)
        NetworkDiagnostics.clear()
        assertEquals(emptyList(), NetworkDiagnostics.snapshot())
        assertEquals("", NetworkDiagnostics.format())
    }
}
