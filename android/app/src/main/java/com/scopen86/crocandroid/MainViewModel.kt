package com.scopen86.crocandroid

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

data class SelectedFile(
    /** Real filesystem path of the copy the Go core will read. */
    val path: String,
    val name: String,
    val size: Long,
)

/**
 * Holds UI-only state: picker copies, option toggles and the list of received
 * files. The transfer itself is owned by [TransferService], so this ViewModel
 * deliberately knows nothing about sockets or the Go session.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val _selectedFiles = MutableStateFlow<List<SelectedFile>>(emptyList())
    val selectedFiles: StateFlow<List<SelectedFile>> = _selectedFiles.asStateFlow()

    private val _receivedFiles = MutableStateFlow<List<File>>(emptyList())
    val receivedFiles: StateFlow<List<File>> = _receivedFiles.asStateFlow()

    private val _copyError = MutableStateFlow<String?>(null)
    val copyError: StateFlow<String?> = _copyError.asStateFlow()

    var receiveCode by mutableStateOf("")

    /** Tab requested by a deep link (0 = send, 1 = receive). */
    var startTab by mutableStateOf(0)

    fun handleReceiveCode(code: String) {
        receiveCode = code.trim()
        startTab = 1
    }
    var askBeforeSend by mutableStateOf(false)
    var confirmSas by mutableStateOf(false)
    var overwriteOnReceive by mutableStateOf(false)
    var disableLocal by mutableStateOf(false)

    /** Send-side compression: "off" | "fast" | "balanced" | "best". */
    var compression by mutableStateOf("fast")

    /** App-specific external dir (no permissions needed): …/files/Crocs. */
    fun outDir(): File {
        val base = getApplication<Application>().getExternalFilesDir(null)
            ?: getApplication<Application>().filesDir
        return File(base, "Crocs").apply { mkdirs() }
    }

    private fun sendInbox(): File =
        File(getApplication<Application>().cacheDir, "send-inbox").apply { mkdirs() }

    /**
     * The Go core works with real paths (it stats, hashes and streams files),
     * so every picked content:// URI is copied into the app cache first.
     * The copies are deleted when the user removes them (or picks again).
     */
    fun onFilesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _copyError.value = null
                val inbox = sendInbox()
                inbox.listFiles()?.forEach { it.delete() }
                val picked = mutableListOf<SelectedFile>()
                for ((index, uri) in uris.withIndex()) {
                    val (displayName, _) = queryNameSize(uri)
                    val dest = uniqueFile(inbox, displayName ?: "file-$index")
                    val resolver = getApplication<Application>().contentResolver
                    val copied = resolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(dest).use { out -> input.copyTo(out) }
                    } ?: error("could not open $displayName")
                    if (copied < 0) error("copy failed for $displayName")
                    picked += SelectedFile(
                        path = dest.absolutePath,
                        name = dest.name,
                        size = dest.length(),
                    )
                }
                _selectedFiles.value = picked
            } catch (e: Exception) {
                _copyError.value = e.message ?: "could not copy picked files"
            }
        }
    }

    fun removeSelected(selected: SelectedFile) {
        File(selected.path).delete()
        _selectedFiles.value = _selectedFiles.value.filterNot { it.path == selected.path }
    }

    fun refreshReceived() {
        viewModelScope.launch(Dispatchers.IO) {
            val files = outDir()
                .listFiles()
                ?.filter { it.isFile }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            _receivedFiles.value = files
        }
    }

    private fun queryNameSize(uri: Uri): Pair<String?, Long> {
        val resolver = getApplication<Application>().contentResolver
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else -1L
                return name to size
            }
        }
        return null to -1L
    }

    private fun uniqueFile(dir: File, rawName: String): File {
        val safe = File(rawName).name.replace(Regex("[/\\\\]"), "_").ifBlank { "file" }
        var candidate = File(dir, safe)
        if (!candidate.exists()) return candidate
        val ext = safe.substringAfterLast('.', "")
        val stem = if (ext.isEmpty()) safe else safe.dropLast(ext.length + 1)
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, if (ext.isEmpty()) "$stem ($n)" else "$stem ($n).$ext")
            n++
        }
        return candidate
    }

}
