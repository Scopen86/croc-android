package com.scopen86.crocandroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class DocumentPathTest {

    private val primary = File("storage/emulated/0")
    private val documents = File("storage/emulated/0/Documents")
    private val external = DocumentPath.EXTERNAL_STORAGE_AUTHORITY

    @Test
    fun resolvesPrimaryStorageDocuments() {
        assertEquals(
            File("storage/emulated/0/Download/Croc/Atlas-Windows.iso").path,
            DocumentPath.resolve("primary:Download/Croc/Atlas-Windows.iso", external, primary, documents)?.path,
        )
        assertEquals(
            File("storage/emulated/0/DCIM/photo.jpg").path,
            DocumentPath.resolve("primary:DCIM/photo.jpg", external, primary, documents)?.path,
        )
    }

    @Test
    fun resolvesHomeToDocuments() {
        assertEquals(
            File("storage/emulated/0/Documents/notes.md").path,
            DocumentPath.resolve("home:notes.md", external, primary, documents)?.path,
        )
    }

    @Test
    fun resolvesOtherVolumesThroughCallback() {
        assertEquals(
            File("storage/1A2B/some/file.txt").path,
            DocumentPath.resolve("1A2B:some/file.txt", external, primary, documents) { volume ->
                File("storage/$volume")
            }?.path,
        )
        assertNull(DocumentPath.resolve("1A2B:some/file.txt", external, primary, documents))
    }

    @Test
    fun resolvesRawDownloadProviderPaths() {
        assertEquals(
            File("/storage/emulated/0/Download/Croc/Atlas-Windows.iso").path,
            DocumentPath.resolve(
                "raw:/storage/emulated/0/Download/Croc/Atlas-Windows.iso",
                DocumentPath.DOWNLOADS_AUTHORITY,
                primary,
                documents,
            )?.path,
        )
        assertEquals(
            File("/storage/emulated/0/Download/file.txt").path,
            DocumentPath.resolve("raw:/storage/emulated/0/Download/file.txt", "anything", primary, documents)?.path,
        )
        assertNull(DocumentPath.resolve("raw:", DocumentPath.DOWNLOADS_AUTHORITY, primary, documents))
    }

    @Test
    fun rejectsUnsupportedProvidersAndMalformedIds() {
        assertNull(DocumentPath.resolve("primary:Download/x", "com.example.provider", primary, documents))
        assertNull(DocumentPath.resolve("1234", DocumentPath.DOWNLOADS_AUTHORITY, primary, documents))
        assertNull(DocumentPath.resolve("", external, primary, documents))
        assertNull(DocumentPath.resolve("no-colon", external, primary, documents))
        assertNull(DocumentPath.resolve("primary:", external, primary, documents))
    }
}
