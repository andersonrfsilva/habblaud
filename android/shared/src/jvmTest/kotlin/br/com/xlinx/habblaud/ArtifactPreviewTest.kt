package br.com.xlinx.habblaud

import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.*
import kotlin.test.*

class ArtifactPreviewTest {
    @Test fun downloadWithoutHardLinksKeepsExistingFile() = runBlocking {
        val temporary = Files.createTempDirectory("zaplaud-download")
        val archive = temporary.resolve("volume.zip")
        try {
            FileSystems.newFileSystem(URI.create("jar:${archive.toUri()}"), mapOf("create" to "true")).use { fs ->
                val root = fs.getPath("/")
                Files.writeString(root.resolve("relatório.txt"), "anterior")
                val download = JvmDownloadTarget(root, "relatório.txt")
                try {
                    download.write("novo".encodeToByteArray(), 4)
                    val saved = download.complete()
                    assertEquals("anterior", Files.readString(root.resolve("relatório.txt")))
                    assertNotEquals("relatório.txt", saved.name)
                    assertEquals("novo", Files.readString(root.resolve(saved.name)))
                    Files.list(root).use { assertEquals(2L, it.count()) }
                } finally { download.abort() }
            }
        } finally {
            Files.deleteIfExists(archive)
            Files.delete(temporary)
        }
    }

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
