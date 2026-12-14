package br.com.xlinx.habblaud

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.*
import kotlin.test.*

class ArtifactPreviewTest {
    @Test fun temporaryFileIsCompleteAndRemovedOnClose() = runBlocking {
        val shown = CompletableDeferred<Path>()
        val job = launch {
            withPreviewFile(4, { write ->
                write(byteArrayOf(1, 2, 99), 2)
                write(byteArrayOf(3, 4), 2)
            }) { shown.complete(it); awaitCancellation() }
        }
        val path = withTimeout(5000) { shown.await() }
        try { assertContentEquals(byteArrayOf(1, 2, 3, 4), Files.readAllBytes(path)) }
        finally { job.cancelAndJoin() }
        assertFalse(Files.exists(path))
    }

    @Test fun oversizedStreamIsNeverDisplayed() = runBlocking {
        assertFailsWith<PreviewTooLarge> {
            withPreviewFile(3, { write -> repeat(2) { write(byteArrayOf(1, 2), 2) } }) { fail("Displayed an oversized preview") }
        }
        Unit
    }

    @Test fun chooseViewerByLastExtension() {
        assertEquals(ArtifactKind.PDF, artifactKind("versão.2.PDF"))
        assertEquals(ArtifactKind.TEXT, artifactKind("relatório.html"))
        assertEquals(ArtifactKind.MARKDOWN, artifactKind("README.MD"))
        assertEquals(ArtifactKind.MARKDOWN, artifactKind("notas.markdown"))
        assertEquals(ArtifactKind.TEXT, artifactKind("leia.md.txt"))
        assertNull(artifactKind("foto.png.exe"))
    }
}
