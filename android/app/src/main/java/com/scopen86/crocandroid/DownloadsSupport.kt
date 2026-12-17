package com.scopen86.crocandroid

import java.io.File

/**
 * Pure helpers for saving received files in the public Downloads folder.
 *
 * Android 11+ scoped storage only allows path-based writes outside the app's
 * own directories with "All files access" (MANAGE_EXTERNAL_STORAGE), so the
 * app asks for that once and falls back to its private folder otherwise.
 */
object DownloadsSupport {
    /** Subfolder of Downloads that holds received files. */
    const val SUBFOLDER = "Croc"

    const val DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"

    fun receiveDir(downloadsRoot: File): File = File(downloadsRoot, SUBFOLDER)

    /**
     * DocumentsUI URI for [folder] (a directory inside [downloadsRoot]), or
     * null when the folder is not under Downloads. Used by "show in folder".
     */
    fun documentUriFor(folder: File, downloadsRoot: File): String? {
        val rootPath = downloadsRoot.absolutePath.trimEnd(File.separatorChar)
        val folderPath = folder.absolutePath.trimEnd(File.separatorChar)
        if (folderPath != rootPath && !folderPath.startsWith(rootPath + File.separator)) return null
        val relative = folderPath.removePrefix(rootPath)
            .trimStart(File.separatorChar)
            .replace(File.separatorChar, '/')
        val docId = if (relative.isEmpty()) "primary:Download" else "primary:Download/$relative"
        return "content://$DOCUMENTS_AUTHORITY/document/${encode(docId)}"
    }

    /** Percent-encodes everything except unreserved characters (RFC 3986). */
    fun encode(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~") {
                append(char)
            } else {
                append('%')
                append(HEX[code shr 4])
                append(HEX[code and 0x0F])
            }
        }
    }

    private const val HEX = "0123456789ABCDEF"
}
