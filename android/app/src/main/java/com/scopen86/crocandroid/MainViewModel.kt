package com.scopen86.crocandroid

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

data class SelectedFile(
    /** Real filesystem path of the file the Go core will read. */
    val path: String,
    val name: String,
    val size: Long,
    /** True when [path] is an app-owned cache copy that may be deleted. */
    val copied: Boolean = true,
)

/** User options persisted across app restarts. */
private data class SavedOptions(
    val askBeforeSend: Boolean = false,
    val confirmSas: Boolean = false,
    val overwriteOnReceive: Boolean = false,
    val disableLocal: Boolean = false,
    val onlyLocal: Boolean = false,
    val compression: String = "fast",
    val useCustomRelay: Boolean = false,
    val relayAddress: String = "",
    val relayPorts: String = "",
    val relayPassword: String = "",
)

/**
 * Holds UI-only state: picker copies, option toggles and the list of received
 * files. The transfer itself is owned by [TransferService], so this ViewModel
 * deliberately knows nothing about sockets or the Go session.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("croc_settings", Context.MODE_PRIVATE)

    private val _selectedFiles = MutableStateFlow<List<SelectedFile>>(emptyList())
    val selectedFiles: StateFlow<List<SelectedFile>> = _selectedFiles.asStateFlow()

    private val _receivedFiles = MutableStateFlow<List<File>>(emptyList())
    val receivedFiles: StateFlow<List<File>> = _receivedFiles.asStateFlow()

    private val _userMessage = MutableStateFlow<String?>(null)
    val userMessage: StateFlow<String?> = _userMessage.asStateFlow()

    private val _compressionEstimate = MutableStateFlow<CompressionEstimate?>(null)
    val compressionEstimate: StateFlow<CompressionEstimate?> = _compressionEstimate.asStateFlow()
    private var estimateJob: Job? = null

    var receiveCode by mutableStateOf("")

    /** Whether the public Downloads folder can be written (All files access). */
    var downloadsGranted by mutableStateOf(hasAllFilesAccess())
        private set

    fun refreshDownloadsAccess() {
        downloadsGranted = hasAllFilesAccess()
    }

    private fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

    /** Tab requested by a deep link (0 = send, 1 = receive). */
    var startTab by mutableStateOf(0)

    private var options by mutableStateOf(loadOptions())

    var askBeforeSend: Boolean
        get() = options.askBeforeSend
        set(value) = updateOptions { it.copy(askBeforeSend = value) }

    var confirmSas: Boolean
        get() = options.confirmSas
        set(value) = updateOptions { it.copy(confirmSas = value) }

    var overwriteOnReceive: Boolean
        get() = options.overwriteOnReceive
        set(value) = updateOptions { it.copy(overwriteOnReceive = value) }

    var disableLocal: Boolean
        get() = options.disableLocal
        set(value) = updateOptions { it.copy(disableLocal = value, onlyLocal = if (value) false else it.onlyLocal) }

    /** Restrict the transfer to the sender's local relay (LAN only). */
    var onlyLocal: Boolean
        get() = options.onlyLocal
        set(value) = updateOptions { it.copy(onlyLocal = value, disableLocal = if (value) false else it.disableLocal) }

    /** Send-side compression: "off" | "fast" | "best". */
    var compression: String
        get() = options.compression
        set(value) {
            updateOptions { it.copy(compression = value) }
            refreshCompressionEstimate()
        }

    var useCustomRelay: Boolean
        get() = options.useCustomRelay
        set(value) = updateOptions { it.copy(useCustomRelay = value) }

    var relayAddress: String
        get() = options.relayAddress
        set(value) = updateOptions { it.copy(relayAddress = value) }

    var relayPorts: String
        get() = options.relayPorts
        set(value) = updateOptions { it.copy(relayPorts = value) }

    var relayPassword: String
        get() = options.relayPassword
        set(value) = updateOptions { it.copy(relayPassword = value) }

    /** Validation errors for the custom relay fields (null when disabled/valid). */
    val relayAddressError: String?
        get() = if (useCustomRelay && disableLocal) RelaySettings.validateAddress(relayAddress) else null

    val relayPortsError: String?
        get() = if (useCustomRelay && disableLocal && RelaySettings.parsePorts(relayPorts) == null) {
            "Use comma-separated ports between 1 and 65535"
        } else {
            null
        }

    val relayConfigValid: Boolean
        get() = relayAddressError == null && relayPortsError == null

    fun handleReceiveCode(code: String) {
        receiveCode = code.trim()
        startTab = 1
    }

    private fun updateOptions(transform: (SavedOptions) -> SavedOptions) {
        val updated = transform(options)
        options = updated
        prefs.edit()
            .putBoolean(KEY_ASK, updated.askBeforeSend)
            .putBoolean(KEY_CONFIRM, updated.confirmSas)
            .putBoolean(KEY_OVERWRITE, updated.overwriteOnReceive)
            .putBoolean(KEY_DISABLE_LOCAL, updated.disableLocal)
            .putBoolean(KEY_ONLY_LOCAL, updated.onlyLocal)
            .putString(KEY_COMPRESSION, updated.compression)
            .putBoolean(KEY_USE_CUSTOM_RELAY, updated.useCustomRelay)
            .putString(KEY_RELAY_ADDRESS, updated.relayAddress)
            .putString(KEY_RELAY_PORTS, updated.relayPorts)
            .putString(KEY_RELAY_PASSWORD, updated.relayPassword)
            .apply()
    }

    private fun loadOptions(): SavedOptions {
        val compression = prefs.getString(KEY_COMPRESSION, "fast")
            ?.takeIf { it in COMPRESSION_LEVELS } ?: "fast"
        return SavedOptions(
            askBeforeSend = prefs.getBoolean(KEY_ASK, false),
            confirmSas = prefs.getBoolean(KEY_CONFIRM, false),
            overwriteOnReceive = prefs.getBoolean(KEY_OVERWRITE, false),
            disableLocal = prefs.getBoolean(KEY_DISABLE_LOCAL, false),
            onlyLocal = prefs.getBoolean(KEY_ONLY_LOCAL, false),
            compression = compression,
            useCustomRelay = prefs.getBoolean(KEY_USE_CUSTOM_RELAY, false),
            relayAddress = prefs.getString(KEY_RELAY_ADDRESS, "").orEmpty(),
            relayPorts = prefs.getString(KEY_RELAY_PORTS, "").orEmpty(),
            relayPassword = prefs.getString(KEY_RELAY_PASSWORD, "").orEmpty(),
        )
    }

    /** App-specific external dir (no permissions needed): …/files/Crocs. */
    fun legacyOutDir(): File {
        val app = getApplication<Application>()
        val base = app.getExternalFilesDir(null) ?: app.filesDir
        return File(base, "Crocs").apply { mkdirs() }
    }

    fun downloadsAccessGranted(): Boolean = downloadsGranted

    /**
     * Where received files are saved: the public Downloads/Croc folder when
     * "All files access" is granted (Android 11+ scoped storage), otherwise
     * the app-specific Crocs folder.
     */
    fun outDir(): File {
        if (downloadsGranted) {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            return DownloadsSupport.receiveDir(downloads).apply { mkdirs() }
        }
        return legacyOutDir()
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
                _userMessage.value = null
                val inbox = sendInbox()
                inbox.listFiles()?.forEach { it.delete() }
                val picked = mutableListOf<SelectedFile>()
                for ((index, uri) in uris.withIndex()) {
                    val (displayName, _) = queryNameSize(uri)
                    // Local storage files already have a readable path: hand
                    // it to the Go core instead of copying gigabytes.
                    val direct = realPathFor(uri)
                    if (direct != null && direct.isFile && direct.canRead()) {
                        Log.i(PICK_TAG, "using real path ${direct.absolutePath}")
                        picked += SelectedFile(
                            path = direct.absolutePath,
                            name = direct.name,
                            size = direct.length(),
                            copied = false,
                        )
                        continue
                    }
                    Log.i(PICK_TAG, "copying $displayName (resolved=${direct?.absolutePath}, authority=${uri.authority}, id=${runCatching { android.provider.DocumentsContract.getDocumentId(uri) }.getOrNull()})")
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
                refreshCompressionEstimate()
            } catch (e: Exception) {
                _userMessage.value = e.message ?: "could not copy picked files"
            }
        }
    }

    /** Real path for file:// and external-storage content:// URIs, if readable. */
    private fun realPathFor(uri: Uri): File? {
        return try {
            when (uri.scheme) {
                "file" -> uri.path?.let(::File)
                "content" -> {
                    val documentId = DocumentsContract.getDocumentId(uri)
                    resolveMediaDocument(uri.authority, documentId)
                        ?: DocumentPath.resolve(
                            documentId = documentId,
                            authority = uri.authority,
                            primaryRoot = Environment.getExternalStorageDirectory(),
                            documentsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                            volumeRoot = { volume -> File("/storage", volume) },
                        )
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Media-store backed picker entries (`msf:` from the Download provider,
     * `document:` from the Media documents provider) map back to a path so
     * large files are not copied through the content resolver.
     */
    private fun resolveMediaDocument(authority: String?, documentId: String): File? {
        val id = when {
            authority == DocumentPath.DOWNLOADS_AUTHORITY && documentId.startsWith("msf:") ->
                documentId.removePrefix("msf:")
            authority == MEDIA_DOCUMENTS_AUTHORITY && documentId.startsWith("document:") ->
                documentId.removePrefix("document:")
            else -> return null
        }.toLongOrNull() ?: return null
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Files.getContentUri("external")
        }
        val queries = listOf(collection, MediaStore.Files.getContentUri("external")).distinct()
        for (uri in queries) {
            try {
                val path = getApplication<Application>().contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns.DATA),
                    "_id = ?",
                    arrayOf(id.toString()),
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
                }
                if (!path.isNullOrBlank()) return File(path)
            } catch (e: Exception) {
                Log.d(PICK_TAG, "could not resolve media id $id on $uri: ${e.message}")
            }
        }
        return null
    }

    fun removeSelected(selected: SelectedFile) {
        if (selected.copied) File(selected.path).delete()
        _selectedFiles.value = _selectedFiles.value.filterNot { it.path == selected.path }
        refreshCompressionEstimate()
    }

    /**
     * Recomputes the estimated on-the-wire size in the background whenever the
     * selection or compression level changes; older runs are cancelled.
     */
    private fun refreshCompressionEstimate() {
        estimateJob?.cancel()
        val files = _selectedFiles.value.map { File(it.path) }
        if (files.isEmpty()) {
            _compressionEstimate.value = null
            return
        }
        val compression = options.compression
        estimateJob = viewModelScope.launch(Dispatchers.IO) {
            val estimate = try {
                CompressionEstimator.estimate(files, compression)
            } catch (e: Exception) {
                null
            }
            _compressionEstimate.value = estimate
        }
    }

    fun refreshReceived() {
        viewModelScope.launch(Dispatchers.IO) { loadReceived() }
    }

    /** Deletes a received file from the app's Crocs folder and refreshes the list. */
    fun deleteReceived(file: File) {
        viewModelScope.launch(Dispatchers.IO) {
            val deleted = file.delete()
            if (!deleted && file.exists()) {
                _userMessage.value = "Could not delete ${file.name}"
            }
            loadReceived()
        }
    }

    private fun loadReceived() {
        val files = outDir()
            .listFiles()
            ?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        _receivedFiles.value = files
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

    private companion object {
        val COMPRESSION_LEVELS = setOf("off", "fast", "best")
        const val PICK_TAG = "CrocPick"
        const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"
        const val KEY_ASK = "ask_before_send"
        const val KEY_CONFIRM = "confirm_sas"
        const val KEY_OVERWRITE = "overwrite_on_receive"
        const val KEY_DISABLE_LOCAL = "disable_local"
        const val KEY_ONLY_LOCAL = "only_local"
        const val KEY_COMPRESSION = "compression"
        const val KEY_USE_CUSTOM_RELAY = "use_custom_relay"
        const val KEY_RELAY_ADDRESS = "relay_address"
        const val KEY_RELAY_PORTS = "relay_ports"
        const val KEY_RELAY_PASSWORD = "relay_password"
    }
}
