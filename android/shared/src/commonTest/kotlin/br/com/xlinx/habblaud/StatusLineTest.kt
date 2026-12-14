package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.SessionStats
import br.com.xlinx.habblaud.data.localTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.Test
import kotlin.test.assertTrue

class StatusLineTest {
    @Test fun sidebarTicksAtTheAgentsNextMinuteEvenAfterResuming() {
        assertEquals(60_000L, nextStatusMinute(12_345, 12_345))
        assertEquals(1L, nextStatusMinute(72_344, 12_345))
        assertEquals(60_000L, nextStatusMinute(72_345, 12_345))
        assertEquals(15_000L, nextStatusMinute(357_345, 12_345))
    }

    @Test fun stopwatchCountsSecondsMinutesAndHours() {
        assertEquals("0:00", stopwatch(-500))
        assertEquals("0:07", stopwatch(7_999))
        assertEquals("12:31", stopwatch(751_000))
        assertEquals("1:02:10", stopwatch(3_730_000))
    }

    @Test fun usageFormatsTokensAndCost() {
        assertEquals("999", compactTokens(999))
        assertEquals("1 k", compactTokens(1_000))
        assertEquals("120,1 k", compactTokens(120_050))
        assertEquals("1,3 M", compactTokens(1_250_000))
        assertEquals("1,23", usageCostDecimal(1.234))
        assertEquals("0,05", usageCostDecimal(0.049))
    }

    @Test fun transcriptSizeFormatsBytesAndRoundedBinaryUnits() {
        assertEquals("0 B", compactBytes(0))
        assertEquals("1023 B", compactBytes(1023))
        assertEquals("1 KB", compactBytes(1024))
        assertEquals("15,5 MB", compactBytes(16_252_928))
    }

    @Test fun usageNeedsAtLeastOneNonzeroVisibleStat() {
        assertFalse(SessionStats(tokensIn = 0, costUSD = 0.0, linesAdded = 0).hasUsage(includeSubagents = true))
        assertTrue(SessionStats(linesRemoved = 1).hasUsage(includeSubagents = false))
        assertTrue(SessionStats(subagents = 1).hasUsage(includeSubagents = true))
        assertFalse(SessionStats(subagents = 1).hasUsage(includeSubagents = false))
    }

    @Test fun activityLosesTrailingEllipsisAndBlankFallsBack() {
        assertEquals("Lendo arquivo", statusLineText("  Lendo arquivo... "))
        assertEquals("Pensando", statusLineText("Pensando…"))
        assertNull(statusLineText("  "))
        assertNull(statusLineText("…"))
        assertNull(statusLineText(null))
    }

    @Test fun serverTimeMovesByClockSkewRoundedToSecond() {
        // Celular 5 s adiantado, com 80 ms de rede: o início do estado anda 5 s, não 5,08 s.
        assertEquals(1_005_000L, localTime(1_000_000, serverNow = 2_000_000, now = 2_005_080))
        assertEquals(1_001_000L, localTime(1_000_000, serverNow = 2_000_000, now = 2_000_500))
        assertEquals(1_000_000L, localTime(1_000_000, serverNow = 2_000_000, now = 1_999_500))
        assertEquals(1_000_000L, localTime(1_000_000, serverNow = 0, now = 9_999_999))
    }
}
