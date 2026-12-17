package br.com.xlinx.habblaud

import br.com.xlinx.habblaud.data.ApiException
import br.com.xlinx.habblaud.data.Note
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotesReloadTest {
    private val note = Note("1", "a", "typed", 1, 1)

    @Test fun retriesAfterNetworkFailureUntilItLoads() = runTest {
        var calls = 0
        var unauthorized = false
        val loaded = reloadNotes({ if (++calls < 3) throw IOException("offline") else listOf(note) }, { unauthorized = true })
        assertEquals(listOf(note), loaded)
        assertEquals(3, calls)
        assertEquals(false, unauthorized)
    }

    @Test fun stopsAndReportsOnUnauthorized() = runTest {
        var calls = 0
        var unauthorized = false
        assertNull(reloadNotes({ calls++; throw ApiException(401) }, { unauthorized = true }))
        assertEquals(1, calls)
        assertEquals(true, unauthorized)
    }
}
