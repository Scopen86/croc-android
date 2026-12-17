package com.scopen86.crocandroid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.scopen86.crocandroid.ui.components.formatBytes
import crocmobile.Crocmobile
import crocmobile.Listener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

data class FileItem(
    val name: String,
    val size: Long,
    val folder: String = "",
)

data class PromptRequest(
    val id: Long,
    val kind: String,
    val name: String,
    val files: List<FileItem>,
    val emptyFolders: Int,
)

data class SasRequest(
    val id: Long,
    val words: List<String>,
)

enum class TransferStatus { IDLE, RUNNING, DONE, ERROR }

data class TransferUiState(
    val status: TransferStatus = TransferStatus.IDLE,
    val isSender: Boolean = false,
    val code: String = "",
    val phase: String = "",
    val message: String = "",
    val currentFile: String = "",
    val currentIndex: Int = 0,
    val totalFiles: Int = 0,
    val totalBytes: Long = 0,
    val doneBytes: Long = 0,
    val prompt: PromptRequest? = null,
    val sas: SasRequest? = null,
    val finishedAt: Long = 0,
)

/**
 * Owns the single Go transfer session. The UI only sends intents in and
 * observes [state]; because this is a foreground service, transfers survive
 * configuration changes and keep running with the screen off.
 *
 * The Go side is relay-only (`croc_no_tailcat`): file data goes over the
 * sender's local relay on the LAN when discovery succeeds, otherwise over
 * the public croc relay. The multicast lock below is what allows the LAN
 * discovery broadcasts to be received on Wi-Fi.
 */
class TransferService : Service() {

    companion object {
        private const val TAG = "CrocTransferService"
        private const val CHANNEL_ID = "transfers"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_SEND = "com.scopen86.crocandroid.SEND"
        const val ACTION_RECEIVE = "com.scopen86.crocandroid.RECEIVE"
        const val ACTION_CANCEL = "com.scopen86.crocandroid.CANCEL"
        private const val RELAY_PROBE_TIMEOUT_MS = 1200
        private const val LAN_DISCOVERY_TIMEOUT_MS = 2500L

        private const val EXTRA_FILES = "files"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_OUT_DIR = "out_dir"
        private const val EXTRA_ASK = "ask"
        private const val EXTRA_CONFIRM = "confirm"
        private const val EXTRA_OVERWRITE = "overwrite"
        private const val EXTRA_DISABLE_LOCAL = "disable_local"
        private const val EXTRA_ONLY_LOCAL = "only_local"
        private const val EXTRA_COMPRESSION = "compression"
        private const val EXTRA_RELAY = "relay"
        private const val EXTRA_RELAY_PORTS = "relay_ports"
        private const val EXTRA_RELAY_PASSWORD = "relay_password"

        private val _state = MutableStateFlow(TransferUiState())

        /** Observed by the UI. Safe to collect from any screen. */
        val state: StateFlow<TransferUiState> = _state.asStateFlow()

        fun sendIntent(
            context: Context,
            files: Array<String>,
            ask: Boolean,
            disableLocal: Boolean,
            compression: String,
            relay: String? = null,
            relayPorts: Array<String> = emptyArray(),
            relayPassword: String? = null,
            onlyLocal: Boolean = false,
        ): Intent = Intent(context, TransferService::class.java).apply {
            action = ACTION_SEND
            putExtra(EXTRA_FILES, files)
            putExtra(EXTRA_ASK, ask)
            putExtra(EXTRA_DISABLE_LOCAL, disableLocal)
            putExtra(EXTRA_ONLY_LOCAL, onlyLocal)
            putExtra(EXTRA_COMPRESSION, compression)
            putRelayExtras(relay, relayPorts, relayPassword)
        }

        fun receiveIntent(
            context: Context,
            code: String,
            outDir: String,
            overwrite: Boolean,
            disableLocal: Boolean,
            confirm: Boolean,
            relay: String? = null,
            relayPorts: Array<String> = emptyArray(),
            relayPassword: String? = null,
            onlyLocal: Boolean = false,
        ): Intent = Intent(context, TransferService::class.java).apply {
            action = ACTION_RECEIVE
            putExtra(EXTRA_CODE, code)
            putExtra(EXTRA_OUT_DIR, outDir)
            putExtra(EXTRA_OVERWRITE, overwrite)
            putExtra(EXTRA_DISABLE_LOCAL, disableLocal)
            putExtra(EXTRA_ONLY_LOCAL, onlyLocal)
            putExtra(EXTRA_CONFIRM, confirm)
            putRelayExtras(relay, relayPorts, relayPassword)
        }

        private fun Intent.putRelayExtras(
            relay: String?,
            relayPorts: Array<String>,
            relayPassword: String?,
        ) {
            if (!relay.isNullOrBlank()) {
                putExtra(EXTRA_RELAY, relay)
                if (relayPorts.isNotEmpty()) putExtra(EXTRA_RELAY_PORTS, relayPorts)
                if (!relayPassword.isNullOrBlank()) putExtra(EXTRA_RELAY_PASSWORD, relayPassword)
            }
        }

        private fun putRelayExtras(config: JSONObject, intent: Intent) {
            val relay = intent.getStringExtra(EXTRA_RELAY)
            if (!relay.isNullOrBlank()) {
                config.put("relay", relay)
                val ports = intent.getStringArrayExtra(EXTRA_RELAY_PORTS)
                if (!ports.isNullOrEmpty()) config.put("relayPorts", org.json.JSONArray(ports))
                val password = intent.getStringExtra(EXTRA_RELAY_PASSWORD)
                if (!password.isNullOrBlank()) config.put("relayPassword", password)
            }
        }

        fun cancelIntent(context: Context): Intent =
            Intent(context, TransferService::class.java).apply { action = ACTION_CANCEL }

        fun answerPrompt(id: Long, approved: Boolean) {
            _state.update { it.copy(prompt = null) }
            try {
                Crocmobile.answerPrompt(id, approved)
            } catch (e: Exception) {
                Log.w(TAG, "answerPrompt failed", e)
            }
        }

        fun answerSas(id: Long, approved: Boolean) {
            _state.update { it.copy(sas = null) }
            try {
                Crocmobile.answerSAS(id, approved)
            } catch (e: Exception) {
                Log.w(TAG, "answerSAS failed", e)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var lastNotificationAt = 0L

    private val goListener = object : Listener {
        override fun onEvent(eventJSON: String) {
            handleEvent(eventJSON)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SEND -> {
                val files = intent.getStringArrayExtra(EXTRA_FILES).orEmpty()
                val config = JSONObject()
                    .put("files", org.json.JSONArray(files))
                    .put("workDir", cacheDir.absolutePath)
                    .put("ask", intent.getBooleanExtra(EXTRA_ASK, false))
                    .put("disableLocal", intent.getBooleanExtra(EXTRA_DISABLE_LOCAL, false))
                    .put("onlyLocal", intent.getBooleanExtra(EXTRA_ONLY_LOCAL, false))
                    .put("compression", intent.getStringExtra(EXTRA_COMPRESSION) ?: "fast")
                putRelayExtras(config, intent)
                beginTransfer(isSender = true, config = config)
            }

            ACTION_RECEIVE -> {
                val config = JSONObject()
                    .put("code", intent.getStringExtra(EXTRA_CODE).orEmpty())
                    .put("workDir", cacheDir.absolutePath)
                    .put("outDir", intent.getStringExtra(EXTRA_OUT_DIR).orEmpty())
                    .put("overwrite", intent.getBooleanExtra(EXTRA_OVERWRITE, false))
                    .put("disableLocal", intent.getBooleanExtra(EXTRA_DISABLE_LOCAL, false))
                    .put("onlyLocal", intent.getBooleanExtra(EXTRA_ONLY_LOCAL, false))
                    .put("confirm", intent.getBooleanExtra(EXTRA_CONFIRM, false))
                putRelayExtras(config, intent)
                beginTransfer(isSender = false, config = config)
            }

            ACTION_CANCEL -> {
                try {
                    Crocmobile.cancelTransfer()
                } catch (e: Exception) {
                    Log.w(TAG, "cancelTransfer failed", e)
                }
            }

            else -> stopSelf()
        }
        // If the system kills us mid-transfer there is nothing sensible to
        // restart automatically; the user can simply start it again.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try {
            Crocmobile.cancelTransfer()
        } catch (e: Exception) {
            Log.w(TAG, "cancelTransfer on destroy failed", e)
        }
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    private fun beginTransfer(isSender: Boolean, config: JSONObject) {
        if (_state.value.status == TransferStatus.RUNNING) {
            Log.w(TAG, "ignoring start request: transfer already running")
            return
        }
        _state.value = TransferUiState(
            status = TransferStatus.RUNNING,
            isSender = isSender,
            code = if (isSender) "" else config.optString("code"),
            phase = "waiting",
            message = if (isSender) "Waiting for recipient…" else "Waiting for sender…",
        )
        try {
            startForegroundWith(buildNotification("Starting transfer…"))
        } catch (e: Exception) {
            // Some OEM builds throw here (e.g. data-sync quota). Continuing
            // without foreground status is better than crashing the transfer.
            Log.w(TAG, "startForeground failed; continuing in background", e)
        }
        scope.launch {
            try {
                applyPublicPoolRelay(isSender, config)
                if (isSender) {
                    Crocmobile.startSend(config.toString(), goListener)
                } else {
                    Crocmobile.startReceive(config.toString(), goListener)
                }
            } catch (e: Exception) {
                fail(e.message ?: "could not start transfer")
            }
        }
    }

    /**
     * Resolves the public relay pool on Android and pins the transfer to the
     * exact relay the peer (croc web/CLI) derives from the code.
     *
     * The Go core falls back to the legacy four-relay pool on Android because
     * its TXT lookup cannot read the system resolver, while croc web and the
     * CLI hash codes against the current DNS directory. Passing the relay (and
     * for senders a code generated for that relay index) explicitly keeps both
     * peers on the same relay. Custom relay settings skip this entirely.
     */
    private suspend fun applyPublicPoolRelay(isSender: Boolean, config: JSONObject) {
        if (!config.optString("relay").isNullOrBlank()) return
        if (config.optBoolean("onlyLocal", false)) {
            // Force LAN: the Go receiver's discovery window is only ~200 ms,
            // so listen here longer and hand it the peer's local relay.
            if (!isSender) {
                val peer = LanPeerDiscovery(applicationContext).find(LAN_DISCOVERY_TIMEOUT_MS)
                if (peer != null) {
                    config.remove("onlyLocal")
                    config.put("disableLocal", true)
                    config.put("relay", peer)
                    Log.i(TAG, "force LAN: using discovered peer relay $peer")
                }
            }
            return
        }
        val code = config.optString("code").trim()
        if (!isSender && code.isEmpty()) return

        val snapshot = try {
            RelayDirectoryLoader(applicationContext).load()
        } catch (e: Exception) {
            Log.w(TAG, "public relay directory resolution failed", e)
            return
        }
        val addresses = snapshot.addresses
        if (addresses.isEmpty()) return
        Log.i(TAG, "public relay directory: ${addresses.size} relays (${snapshot.source})")

        try {
            if (isSender) {
                val index = selectPublicRelayIndex(addresses)
                val relay = addresses[index]
                val generated = PublicRelayDirectory.generateCodeForRelay(index, addresses.size) {
                    Crocmobile.generateCode()
                }
                config.put("relay", relay)
                config.put("code", generated)
                _state.update { it.copy(code = generated) }
                notifyProgress("Share this code: $generated")
                Log.i(TAG, "sender pinned to public relay $relay for code $generated")
            } else {
                val relay = PublicRelayDirectory.addressForCode(code, addresses) ?: return
                config.put("relay", relay)
                Log.i(TAG, "receiver pinned to public relay $relay for code $code")
            }
        } catch (e: Exception) {
            // Leave the config untouched so the Go core can still try its own
            // (legacy) public relay path instead of failing the transfer.
            Log.w(TAG, "public relay selection failed; using Go core defaults", e)
        }
    }

    private suspend fun selectPublicRelayIndex(addresses: List<String>): Int = coroutineScope {
        val results = addresses.mapIndexed { index, address ->
            async(Dispatchers.IO) {
                val probe = PublicRelayDirectory.splitAddress(address) ?: return@async null
                val started = System.nanoTime()
                val reachable = try {
                    Socket().use { socket ->
                        socket.tcpNoDelay = true
                        socket.connect(InetSocketAddress(probe.first, probe.second), RELAY_PROBE_TIMEOUT_MS)
                    }
                    true
                } catch (e: Exception) {
                    false
                }
                if (reachable) index to (System.nanoTime() - started) else null
            }
        }.awaitAll()
        results.filterNotNull().minByOrNull { it.second }?.first ?: 0
    }

    private fun handleEvent(eventJSON: String) {
        val ev = try {
            JSONObject(eventJSON)
        } catch (e: Exception) {
            Log.w(TAG, "ignoring malformed event: $eventJSON", e)
            return
        }
        when (ev.optString("type")) {
            "code" -> {
                val code = ev.optString("code")
                _state.update { it.copy(code = code, message = "Code: $code") }
                notifyProgress("Share this code: $code")
            }

            "progress" -> {
                _state.update {
                    it.copy(
                        phase = ev.optString("phase"),
                        currentFile = ev.optString("currentFile"),
                        currentIndex = ev.optInt("currentIndex"),
                        totalFiles = ev.optInt("totalFiles"),
                        totalBytes = ev.optLong("totalBytes"),
                        doneBytes = ev.optLong("doneBytes"),
                    )
                }
                val text = buildString {
                    append(progressText())
                    val cur = _state.value.currentFile
                    if (cur.isNotEmpty()) append(" — ").append(cur)
                }
                notifyProgress(text, throttle = true)
            }

            "prompt" -> {
                val files = mutableListOf<FileItem>()
                val arr = ev.optJSONArray("files")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val f = arr.optJSONObject(i) ?: continue
                        files += FileItem(
                            name = f.optString("name"),
                            size = f.optLong("size"),
                            folder = f.optString("folder"),
                        )
                    }
                }
                val request = PromptRequest(
                    id = ev.optLong("id"),
                    kind = ev.optString("kind"),
                    name = ev.optString("name"),
                    files = files,
                    emptyFolders = ev.optInt("emptyFolders"),
                )
                _state.update { it.copy(prompt = request) }
                notifyProgress("Waiting for your confirmation…")
            }

            "sas" -> {
                val words = mutableListOf<String>()
                val arr = ev.optJSONArray("words")
                if (arr != null) {
                    for (i in 0 until arr.length()) words += arr.optString(i)
                }
                _state.update { it.copy(sas = SasRequest(id = ev.optLong("id"), words = words)) }
                notifyProgress("Verify the two words to continue…")
            }

            "done" -> {
                val raw = ev.optString("message")
                val message = if (raw.isBlank() || raw.equals("transfer complete", ignoreCase = true)) {
                    "Transfer complete"
                } else {
                    raw
                }
                _state.update {
                    it.copy(
                        status = TransferStatus.DONE,
                        phase = "done",
                        message = message,
                        prompt = null,
                        sas = null,
                        finishedAt = System.currentTimeMillis(),
                    )
                }
                finishInBackground()
            }

            "error" -> {
                val message = ev.optString("message", "Transfer failed")
                _state.update {
                    it.copy(
                        status = TransferStatus.ERROR,
                        message = message,
                        prompt = null,
                        sas = null,
                        finishedAt = System.currentTimeMillis(),
                    )
                }
                finishInBackground()
            }
        }
    }

    private fun progressText(): String {
        val s = _state.value
        val phaseLabel = when (s.phase) {
            "waiting" -> "Waiting for peer…"
            "connected" -> "Connected to peer"
            "negotiating" -> "Negotiating transfer…"
            "transferring" -> "Transferring"
            "finishing" -> "Finishing…"
            else -> s.phase.ifEmpty { "Transferring" }
        }
        return if (s.totalBytes > 0) {
            val percent = (s.doneBytes * 100 / s.totalBytes).coerceIn(0, 100)
            "$phaseLabel (${formatBytes(s.doneBytes)} / ${formatBytes(s.totalBytes)}, $percent%)"
        } else {
            phaseLabel
        }
    }

    private fun fail(message: String) {
        _state.update {
            it.copy(
                status = TransferStatus.ERROR,
                message = message,
                finishedAt = System.currentTimeMillis(),
            )
        }
        finishInBackground()
    }

    private fun finishInBackground() {
        mainHandler.post {
            try {
                stopForeground(Service.STOP_FOREGROUND_REMOVE)
            } catch (e: Exception) {
                Log.w(TAG, "stopForeground failed", e)
            }
            stopSelf()
        }
    }

    // --- locks -------------------------------------------------------------

    private fun acquireLocks() {
        try {
            val wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("croc-mobile").apply {
                setReferenceCounted(false)
                acquire()
            }
            wifiLock = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "croc-mobile")
            } else {
                @Suppress("DEPRECATION")
                wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "croc-mobile")
            }).apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not acquire Wi-Fi locks (LAN discovery may fail)", e)
        }
        try {
            val power = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "croc:transfer").apply {
                setReferenceCounted(false)
                acquire(12L * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not acquire wake lock", e)
        }
    }

    private fun releaseLocks() {
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
            Log.w(TAG, "releasing locks failed", e)
        }
        multicastLock = null
        wifiLock = null
        wakeLock = null
    }

    // --- notification ------------------------------------------------------

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "File transfers",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Ongoing croc send/receive transfers" }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this, 0, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, TransferService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("croc transfer")
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
            .build()
    }

    private fun startForegroundWith(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notifyProgress(text: String, throttle: Boolean = false) {
        val now = System.currentTimeMillis()
        if (throttle && now - lastNotificationAt < 1000L) return
        lastNotificationAt = now
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (e: Exception) {
            Log.w(TAG, "notification update failed", e)
        }
    }
}
