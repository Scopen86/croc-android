package com.scopen86.crocandroid

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the screen awake while the app is in the foreground so an
        // in-progress transfer stays visible (the foreground service's wake
        // lock covers transfers after the screen eventually turns off).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handleIntent(intent)
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Color(0xFF2E7D32),
                    onPrimary = Color.White,
                ),
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    CrocApp(viewModel)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshReceived()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** Prefills the receive code from a sender link (`?code=…`) or an extra. */
    private fun handleIntent(intent: Intent?) {
        val code = intent?.data?.getQueryParameter("code")
            ?: intent?.getStringExtra("code")
        if (!code.isNullOrBlank()) {
            viewModel.handleReceiveCode(code)
        }
    }
}

@Composable
private fun CrocApp(viewModel: MainViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val transfer by TransferService.state.collectAsState()
    val selectedFiles by viewModel.selectedFiles.collectAsState()
    val receivedFiles by viewModel.receivedFiles.collectAsState()
    val copyError by viewModel.copyError.collectAsState()

    var tab by remember { mutableStateOf(viewModel.startTab) } // 0 = send, 1 = receive
    LaunchedEffect(viewModel.startTab) { tab = viewModel.startTab }
    val running = transfer.status == TransferStatus.RUNNING

    LaunchedEffect(transfer.status, transfer.finishedAt) {
        if (transfer.status == TransferStatus.DONE && !transfer.isSender) {
            viewModel.refreshReceived()
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.onFilesPicked(uris)
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* starting without it only loses notifications */ }

    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun startTransfer(intent: Intent) {
        ensureNotificationPermission()
        ContextCompat.startForegroundService(context, intent)
    }

    transfer.prompt?.let { prompt ->
        PromptDialog(
            prompt = prompt,
            onAnswer = { approved -> TransferService.answerPrompt(prompt.id, approved) },
        )
    }
    transfer.sas?.let { sas ->
        SasDialog(
            sas = sas,
            onAnswer = { approved -> TransferService.answerSas(sas.id, approved) },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "croc mobile",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            "Send and receive files with croc. On the same Wi-Fi the transfer " +
                "goes directly between devices; otherwise it uses the croc relay. " +
                "Everything is end-to-end encrypted.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TabButton("Send files", selected = tab == 0, modifier = Modifier.weight(1f)) { tab = 0 }
            TabButton("Receive files", selected = tab == 1, modifier = Modifier.weight(1f)) { tab = 1 }
        }

        if (tab == 0) {
            SendTab(
                viewModel = viewModel,
                selectedFiles = selectedFiles,
                running = running,
                onPick = { pickLauncher.launch(arrayOf("*/*")) },
                onSend = {
                    startTransfer(
                        TransferService.sendIntent(
                            context,
                            selectedFiles.map { it.path }.toTypedArray(),
                            ask = viewModel.askBeforeSend,
                            disableLocal = viewModel.disableLocal,
                            compression = viewModel.compression,
                        )
                    )
                },
            )
        } else {
            ReceiveTab(
                viewModel = viewModel,
                receivedFiles = receivedFiles,
                running = running,
                onReceive = {
                    startTransfer(
                        TransferService.receiveIntent(
                            context,
                            code = viewModel.receiveCode.trim(),
                            outDir = viewModel.outDir().absolutePath,
                            overwrite = viewModel.overwriteOnReceive,
                            disableLocal = viewModel.disableLocal,
                            confirm = viewModel.confirmSas,
                        )
                    )
                },
                onShareFile = { file -> shareFile(context, file) },
            )
        }

        if (transfer.status != TransferStatus.IDLE) {
            TransferStatusCard(
                transfer = transfer,
                onCopyCode = { clipboard.setText(AnnotatedString(transfer.code)) },
                onCancel = { context.startService(TransferService.cancelIntent(context)) },
            )
        }

        copyError?.let { error ->
            Text(error, color = MaterialTheme.colorScheme.error)
        }

        Text(
            "Core: croc (Go) via gomobile · Relay path and LAN-direct path are both supported.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TabButton(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Text(label)
    }
}

@Composable
private fun SendTab(
    viewModel: MainViewModel,
    selectedFiles: List<SelectedFile>,
    running: Boolean,
    onPick: () -> Unit,
    onSend: () -> Unit,
) {
    if (!running) {
        Button(onClick = onPick, modifier = Modifier.fillMaxWidth()) {
            Text("Pick files")
        }
        if (selectedFiles.isEmpty()) {
            Text(
                "No files selected yet. Picked files are copied into the app " +
                    "first, because the Go core reads real file paths.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            for (file in selectedFiles) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(file.name, fontWeight = FontWeight.Medium)
                            Text(formatBytes(file.size), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { viewModel.removeSelected(file) }) {
                            Text("Remove")
                        }
                    }
                }
            }
        }
        OptionRow(
            "Ask for confirmation before sending",
            checked = viewModel.askBeforeSend,
            onCheckedChange = { viewModel.askBeforeSend = it },
        )
        OptionRow(
            "Force relay (disable LAN direct)",
            checked = viewModel.disableLocal,
            onCheckedChange = { viewModel.disableLocal = it },
        )
        CompressionSelector(
            selected = viewModel.compression,
            onSelect = { viewModel.compression = it },
        )
        Button(
            onClick = onSend,
            enabled = selectedFiles.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (selectedFiles.size == 1) "Send 1 file" else "Send ${selectedFiles.size} files")
        }
    } else {
        Text("Sending in progress — see status below.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ReceiveTab(
    viewModel: MainViewModel,
    receivedFiles: List<File>,
    running: Boolean,
    onReceive: () -> Unit,
    onShareFile: (File) -> Unit,
) {
    val outDir = remember { viewModel.outDir() }
    if (!running) {
        OutlinedTextField(
            value = viewModel.receiveCode,
            onValueChange = { viewModel.receiveCode = it },
            label = { Text("Receive code") },
            placeholder = { Text("word-word-word") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (viewModel.receiveCode.isNotBlank()) onReceive() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Received files are saved to:\n${outDir.absolutePath}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OptionRow(
            "Overwrite / resume existing files",
            checked = viewModel.overwriteOnReceive,
            onCheckedChange = { viewModel.overwriteOnReceive = it },
        )
        OptionRow(
            "Verify two words (SAS confirm)",
            checked = viewModel.confirmSas,
            onCheckedChange = { viewModel.confirmSas = it },
        )
        OptionRow(
            "Force relay (disable LAN direct)",
            checked = viewModel.disableLocal,
            onCheckedChange = { viewModel.disableLocal = it },
        )
        Button(
            onClick = onReceive,
            enabled = viewModel.receiveCode.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Receive")
        }
    } else {
        Text("Receiving in progress — see status below.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    Text("Received files", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    if (receivedFiles.isEmpty()) {
        Text(
            "Nothing received yet. Tap a file after a successful receive to share or save it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        for (file in receivedFiles) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onShareFile(file) },
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(file.name, fontWeight = FontWeight.Medium)
                    Text(
                        "${formatBytes(file.length())} · " +
                            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(file.lastModified())),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferStatusCard(
    transfer: TransferUiState,
    onCopyCode: () -> Unit,
    onCancel: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (transfer.isSender) "Sending" else "Receiving",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )

            if (transfer.isSender && transfer.code.isNotEmpty()) {
                Text("Share this code with the recipient:", style = MaterialTheme.typography.bodySmall)
                SelectionContainer {
                    Text(
                        transfer.code,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                OutlinedButton(onClick = onCopyCode) { Text("Copy code") }
            }

            when (transfer.status) {
                TransferStatus.RUNNING -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator()
                        Column {
                            Text(phaseLabel(transfer.phase), fontWeight = FontWeight.Medium)
                            if (transfer.currentFile.isNotEmpty()) {
                                Text(
                                    if (transfer.totalFiles > 0) {
                                        "File ${transfer.currentIndex + 1} of ${transfer.totalFiles}: ${transfer.currentFile}"
                                    } else {
                                        transfer.currentFile
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    if (transfer.totalBytes > 0) {
                        val fraction = (transfer.doneBytes.toFloat() / transfer.totalBytes.toFloat()).coerceIn(0f, 1f)
                        TransferProgressBar(fraction)
                        Text(
                            "${formatBytes(transfer.doneBytes)} / ${formatBytes(transfer.totalBytes)} " +
                                "(${(fraction * 100).toInt()}%)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                        Text("Cancel transfer", color = MaterialTheme.colorScheme.error)
                    }
                }

                TransferStatus.DONE -> Text(
                    transfer.message.ifEmpty { "Transfer complete" },
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )

                TransferStatus.ERROR -> Text(
                    transfer.message.ifEmpty { "Transfer failed" },
                    color = MaterialTheme.colorScheme.error,
                )

                TransferStatus.IDLE -> Unit
            }

            if (transfer.status == TransferStatus.RUNNING && transfer.message.isNotEmpty() &&
                transfer.code.isEmpty()
            ) {
                Text(transfer.message, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PromptDialog(prompt: PromptRequest, onAnswer: (Boolean) -> Unit) {
    val (title, body, positiveLabel) = when (prompt.kind) {
        "accept" -> Triple("Accept transfer?", buildPromptBody(prompt), "Accept")
        "send" -> Triple("Send to peer?", buildPromptBody(prompt), "Send")
        "overwrite" -> Triple(
            "File already exists",
            "${prompt.name} already exists. Overwrite it and resume the transfer?",
            "Overwrite",
        )
        else -> Triple("Confirm", buildPromptBody(prompt), "Confirm")
    }
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }) { Text(positiveLabel) }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }) { Text("Decline") }
        },
    )
}

private fun buildPromptBody(prompt: PromptRequest): String = buildString {
    if (prompt.name.isNotEmpty()) {
        append("Peer: ").append(prompt.name).append("\n\n")
    }
    if (prompt.files.isEmpty() && prompt.emptyFolders == 0) {
        append("No file details available.")
    } else {
        append("Files:\n")
        prompt.files.forEach { append("• ").append(it.name).append(" (").append(formatBytes(it.size)).append(")\n") }
        if (prompt.emptyFolders > 0) {
            append("• ").append(prompt.emptyFolders).append(" empty folder(s)\n")
        }
    }
}

@Composable
private fun SasDialog(sas: SasRequest, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text("Verify the two words") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Both devices must show the same two words. Compare them, then approve only if they match.")
                sas.words.forEach { word ->
                    Text(word, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAnswer(true) }) { Text("Words match") }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }) { Text("Refuse") }
        },
    )
}

@Composable
private fun CompressionSelector(selected: String, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Compression", fontWeight = FontWeight.Medium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TabButton("Off", selected = selected == "off", modifier = Modifier.weight(1f)) { onSelect("off") }
            TabButton("Fast", selected = selected == "fast", modifier = Modifier.weight(1f)) { onSelect("fast") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TabButton("Balanced", selected = selected == "balanced", modifier = Modifier.weight(1f)) { onSelect("balanced") }
            TabButton("Best", selected = selected == "best", modifier = Modifier.weight(1f)) { onSelect("best") }
        }
        Text(
            when (selected) {
                "off" -> "No compression — fastest, but the full size goes over the wire."
                "balanced" -> "Fast DEFLATE (level 1) — good saving on text/logs, low CPU cost."
                "best" -> "Best compression (level 9) — smallest size, slowest, more battery."
                else -> "Huffman only (croc default) — almost free CPU-wise, modest saving."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OptionRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun TransferProgressBar(fraction: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

private fun phaseLabel(phase: String): String = when (phase) {
    "waiting" -> "Waiting for peer…"
    "connected" -> "Connected to peer"
    "negotiating" -> "Negotiating transfer…"
    "transferring" -> "Transferring…"
    "finishing" -> "Finishing…"
    "done" -> "Done"
    else -> phase.ifEmpty { "Working…" }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
}

private fun shareFile(context: Context, file: File) {
    val uri: Uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file,
    )
    val mime = MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(file.extension.lowercase(Locale.ROOT)) ?: "*/*"
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Share file…"))
}
