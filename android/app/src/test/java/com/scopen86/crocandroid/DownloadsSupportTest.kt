package com.scopen86.crocandroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class DownloadsSupportTest {

    private val downloads = File("storage/emulated/0/Download")

    @Test
    fun receiveDirIsCrocUnderDownloads() {
        assertEquals(
            File("storage/emulated/0/Download/Croc").path,
            DownloadsSupport.receiveDir(downloads).path,
        )
    }

    @Test
    fun buildsDocumentsUriForDownloadsFolder() {
        assertEquals(
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FCroc",
            DownloadsSupport.documentUriFor(File(downloads, "Croc"), downloads),
        )
        assertEquals(
            "content://com.android.externalstorage.documents/document/primary%3ADownload",
            DownloadsSupport.documentUriFor(downloads, downloads),
        )
        assertEquals(
            "content://com.android.externalstorage.documents/document/primary%3ADownload%2FCroc%20Mobile",
            DownloadsSupport.documentUriFor(File(downloads, "Croc Mobile"), downloads),
        )
    }

    @Test
    fun rejectsFoldersOutsideDownloads() {
        assertNull(DownloadsSupport.documentUriFor(File("storage/emulated/0/Android/data/x/files"), downloads))
        assertNull(DownloadsSupport.documentUriFor(File("storage/emulated/0/Downloaded"), downloads))
    }

    @Test
    fun encodesUnreservedCharactersOnly() {
        assertEquals("abc-123._~", DownloadsSupport.encode("abc-123._~"))
        assertEquals("primary%3ADownload%2FCroc", DownloadsSupport.encode("primary:Download/Croc"))
        assertEquals("a%20b", DownloadsSupport.encode("a b"))
    }
}
