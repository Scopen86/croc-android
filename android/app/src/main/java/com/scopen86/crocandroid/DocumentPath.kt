package com.scopen86.crocandroid

import java.io.File

/**
 * Resolves a Storage Access Framework document ID to a real filesystem path,
 * so local files can be sent without copying them into the app cache first.
 *
 * Handles Android's external-storage provider (`primary:`, `home:`, volume
 * IDs) and Download provider entries that expose a `raw:` path.
 */
object DocumentPath {
    const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    const val DOWNLOADS_AUTHORITY = "com.android.providers.downloads.documents"

    fun resolve(
        documentId: String,
        authority: String?,
        primaryRoot: File,
        documentsRoot: File,
        volumeRoot: (String) -> File? = { null },
    ): File? {
        if (documentId.startsWith("raw:")) {
            val raw = documentId.removePrefix("raw:")
            if (raw.isBlank()) return null
            return File(raw)
        }
        if (authority != EXTERNAL_STORAGE_AUTHORITY) return null
        val parts = documentId.split(":", limit = 2)
        if (parts.size != 2 || parts[1].isBlank()) return null
        val root = when (parts[0].lowercase()) {
            "primary" -> primaryRoot
            "home" -> documentsRoot
            else -> volumeRoot(parts[0]) ?: return null
        }
        return File(root, parts[1].trimStart('/'))
    }
}
