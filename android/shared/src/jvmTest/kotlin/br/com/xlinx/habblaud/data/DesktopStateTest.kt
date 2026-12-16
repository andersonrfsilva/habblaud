package br.com.xlinx.habblaud.data

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopStateTest {
    @Test fun writeDoesNotConsumeAnExistingTemporaryFile() {
        val directory = Files.createTempDirectory("zaplaud-state")
        val state = directory.resolve("state.json")
        val existing = directory.resolve("state.json.tmp")
        try {
            Files.writeString(state, "{}")
            Files.writeString(existing, "anterior")
            protectedWrite(state.toString(), """{"value":1}""")
            assertEquals("""{"value":1}""", Files.readString(state))
            assertEquals("anterior", Files.readString(existing))
            Files.list(directory).use { assertEquals(2L, it.count()) }
        } finally {
            Files.list(directory).use { files -> files.forEach { Files.delete(it) } }
            Files.delete(directory)
        }
    }
}
