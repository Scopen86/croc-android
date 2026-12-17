package com.scopen86.crocandroid

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.scopen86.crocandroid.ui.components.AboutDialog
import com.scopen86.crocandroid.ui.components.CompressionSelector
import com.scopen86.crocandroid.ui.components.DeleteFileDialog
import com.scopen86.crocandroid.ui.components.EmptyStateCard
import com.scopen86.crocandroid.ui.components.OptionSwitchRow
import com.scopen86.crocandroid.ui.components.PromptDialog
import com.scopen86.crocandroid.ui.components.ReceivedFileRow
import com.scopen86.crocandroid.ui.components.SasDialog
import com.scopen86.crocandroid.ui.components.SelectedFileRow
import com.scopen86.crocandroid.ui.components.TransferHeroCard
import com.scopen86.crocandroid.ui.components.formatBytes
import com.scopen86.crocandroid.ui.theme.CrocTheme
import com.scopen86.crocandroid.ui.theme.TabularMonospaceStyle
import kotlinx.coroutines.launch
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Keep the screen awake while the app is in the foreground so an
        // in-progress transfer stays visible (the foreground service's wake
        // lock covers transfers after the screen eventually turns off).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handleIntent(intent)
        setContent {
            CrocTheme {
                CrocApp(viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshDownloadsAccess()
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CrocApp(viewModel: MainViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val transfer by TransferService.state.collectAsState()
    val selectedFiles by viewModel.selectedFiles.collectAsState()
    val receivedFiles by viewModel.receivedFiles.collectAsState()
    val userMessage by viewModel.userMessage.collectAsState()

    var showAbout by remember { mutableStateOf(false) }
    var dismissedFinishedAt by rememberSaveable { mutableLongStateOf(0L) }

    val running = transfer.status == TransferStatus.RUNNING
    val showTransferCard = transfer.status == TransferStatus.RUNNING ||
        (transfer.status != TransferStatus.IDLE && transfer.finishedAt != dismissedFinishedAt)

    LaunchedEffect(transfer.status, transfer.finishedAt) {
        if (transfer.status == TransferStatus.DONE && !transfer.isSender) {
            viewModel.refreshReceived()
        }
    }

    LaunchedEffect(userMessage) {
        userMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    fun customRelay(): String? =
        viewModel.relayAddress.trim().takeIf { viewModel.useCustomRelay && viewModel.disableLocal }

    fun customRelayPorts(): Array<String> =
        if (viewModel.useCustomRelay && viewModel.disableLocal) {
            RelaySettings.parsePorts(viewModel.relayPorts).orEmpty().toTypedArray()
        } else {
            emptyArray()
        }

    fun customRelayPassword(): String? =
        viewModel.relayPassword.trim()
            .takeIf { viewModel.useCustomRelay && viewModel.disableLocal && it.isNotBlank() }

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
    if (showAbout) {
        val versionName = remember {
            try {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
            } catch (e: Exception) {
                "?"
            }
        }
        AboutDialog(
            outDirPath = remember { viewModel.outDir().absolutePath },
            versionName = versionName,
            onDismiss = { showAbout = false },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "croc mobile",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_lock),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = "E2E",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showAbout = true }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_info),
                            contentDescription = "About Croc Mobile",
                        )
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = viewModel.startTab == 0,
                    onClick = { viewModel.startTab = 0 },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_upload),
                            contentDescription = null,
                        )
                    },
                    label = { Text("Send") },
                )
                NavigationBarItem(
                    selected = viewModel.startTab == 1,
                    onClick = { viewModel.startTab = 1 },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_download),
                            contentDescription = null,
                        )
                    },
                    label = { Text("Receive") },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (showTransferCard) {
                TransferHeroCard(
                    transfer = transfer,
                    onCopyCode = {
                        clipboard.setText(AnnotatedString(transfer.code))
                        scope.launch {
                            snackbarHostState.showSnackbar("Code copied to clipboard")
                        }
                    },
                    onShareLink = { shareCodeLink(context, transfer.code) },
                    onCancel = { context.startService(TransferService.cancelIntent(context)) },
                    onDismiss = { dismissedFinishedAt = transfer.finishedAt },
                )
            }

            if (viewModel.startTab == 0) {
                SendScreen(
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
                                relay = customRelay(),
                                relayPorts = customRelayPorts(),
                                relayPassword = customRelayPassword(),
                                onlyLocal = viewModel.onlyLocal,
                            )
                        )
                    },
                )
            } else {
                ReceiveScreen(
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
                                relay = customRelay(),
                                relayPorts = customRelayPorts(),
                                relayPassword = customRelayPassword(),
                                onlyLocal = viewModel.onlyLocal,
                            )
                        )
                    },
                    onOpenFile = { file -> openFile(context, file) },
                    onShowFolder = { file -> showInFolder(context, file) },
                    onDeleteFile = { file -> viewModel.deleteReceived(file) },
                )
            }
        }
    }
}

@Composable
private fun SendScreen(
    viewModel: MainViewModel,
    selectedFiles: List<SelectedFile>,
    running: Boolean,
    onPick: () -> Unit,
    onSend: () -> Unit,
) {
    if (!running) {
        if (selectedFiles.isEmpty()) {
            EmptyStateCard(
                iconRes = R.drawable.ic_upload,
                title = "Choose files to send",
                subtitle = "Same Wi-Fi transfers go directly between devices; otherwise croc uses the encrypted relay.",
                actionLabel = "Pick files",
                onAction = onPick,
            )
        } else {
            val totalSize = remember(selectedFiles) { selectedFiles.sumOf { it.size } }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (selectedFiles.size == 1) {
                        "1 file · ${formatBytes(totalSize)}"
                    } else {
                        "${selectedFiles.size} files · ${formatBytes(totalSize)}"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                TextButton(
                    onClick = onPick,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Change")
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                selectedFiles.forEach { file ->
                    SelectedFileRow(
                        file = file,
                        onRemove = { viewModel.removeSelected(file) },
                    )
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CompressionSelector(
                    selected = viewModel.compression,
                    onSelect = { viewModel.compression = it },
                )
                val estimate by viewModel.compressionEstimate.collectAsState()
                estimate?.let { est ->
                    Text(
                        text = if (viewModel.compression == "off") {
                            "On the wire: ${formatBytes(est.estimatedBytes)} (no compression)"
                        } else {
                            "Rough estimate on the wire: ~${formatBytes(est.estimatedBytes)} of ${formatBytes(est.originalBytes)} (${(est.savedFraction * 100).toInt()}% saved)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                )
                OptionSwitchRow(
                    title = "Ask before sending",
                    subtitle = "Confirm recipient prompt before sending bytes",
                    checked = viewModel.askBeforeSend,
                    onCheckedChange = { viewModel.askBeforeSend = it },
                )
                OptionSwitchRow(
                    title = "Force relay",
                    subtitle = "Skip LAN discovery and transfer via public relay",
                    checked = viewModel.disableLocal,
                    onCheckedChange = { viewModel.disableLocal = it },
                )
                OptionSwitchRow(
                    title = "Force LAN",
                    subtitle = "Only use direct local-network connections (no internet relay)",
                    checked = viewModel.onlyLocal,
                    onCheckedChange = { viewModel.onlyLocal = it },
                )
                if (viewModel.onlyLocal) {
                    val lanHint = remember { LanPeerFinder.relayHint(localIpv4()) }
                    if (lanHint != null) {
                        Text(
                            text = "Other device on this network: $lanHint",
                            style = MaterialTheme.typography.bodySmall.merge(TabularMonospaceStyle),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (viewModel.disableLocal) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                    CustomRelaySettings(viewModel)
                }
            }
        }

        Button(
            onClick = onSend,
            enabled = selectedFiles.isNotEmpty() && viewModel.relayConfigValid,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            shape = RoundedCornerShape(14.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_upload),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                when (selectedFiles.size) {
                    0 -> "Send files"
                    1 -> "Send 1 file"
                    else -> "Send ${selectedFiles.size} files"
                }
            )
        }
    }
}

@Composable
private fun CustomRelaySettings(viewModel: MainViewModel) {
    OptionSwitchRow(
        title = "Custom relay",
        subtitle = "Use your own croc relay instead of the public pool",
        checked = viewModel.useCustomRelay,
        onCheckedChange = { viewModel.useCustomRelay = it },
    )
    if (!viewModel.useCustomRelay) return

    val addressError = viewModel.relayAddressError
    OutlinedTextField(
        value = viewModel.relayAddress,
        onValueChange = { viewModel.relayAddress = it },
        label = { Text("Relay address") },
        placeholder = { Text("relay.example.com:9009") },
        singleLine = true,
        isError = addressError != null,
        supportingText = {
            Text(addressError ?: "host:port of your croc relay")
        },
        modifier = Modifier.fillMaxWidth(),
    )

    val portsError = viewModel.relayPortsError
    OutlinedTextField(
        value = viewModel.relayPorts,
        onValueChange = { viewModel.relayPorts = it },
        label = { Text("Relay ports (optional)") },
        placeholder = { Text("9009,9010,9011,9012,9013") },
        singleLine = true,
        isError = portsError != null,
        supportingText = {
            Text(
                portsError
                    ?: "Data ports advertised by the relay; blank uses ${RelaySettings.DEFAULT_PORTS_HINT}"
            )
        },
        modifier = Modifier.fillMaxWidth(),
    )

    OutlinedTextField(
        value = viewModel.relayPassword,
        onValueChange = { viewModel.relayPassword = it },
        label = { Text("Relay password (optional)") },
        placeholder = { Text("default") },
        singleLine = true,
        supportingText = { Text("Blank uses croc's default relay password") },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ReceiveScreen(
    viewModel: MainViewModel,
    receivedFiles: List<File>,
    running: Boolean,
    onReceive: () -> Unit,
    onOpenFile: (File) -> Unit,
    onShowFolder: (File) -> Unit,
    onDeleteFile: (File) -> Unit,
) {
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<File?>(null) }
    pendingDelete?.let { file ->
        DeleteFileDialog(
            fileName = file.name,
            onConfirm = {
                onDeleteFile(file)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    if (!running) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = viewModel.receiveCode,
                    onValueChange = { viewModel.receiveCode = it },
                    label = { Text("Transfer code") },
                    placeholder = { Text("word-word-word") },
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                    singleLine = true,
                    trailingIcon = {
                        if (viewModel.receiveCode.isNotEmpty()) {
                            IconButton(onClick = { viewModel.receiveCode = "" }) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close),
                                    contentDescription = "Clear transfer code",
                                )
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (viewModel.receiveCode.isNotBlank() && viewModel.relayConfigValid) {
                                onReceive()
                            }
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = onReceive,
                    enabled = viewModel.receiveCode.isNotBlank() && viewModel.relayConfigValid,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_download),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Receive")
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OptionSwitchRow(
                    title = "Overwrite / resume existing",
                    subtitle = "Resume partial files or replace matching names",
                    checked = viewModel.overwriteOnReceive,
                    onCheckedChange = { viewModel.overwriteOnReceive = it },
                )
                OptionSwitchRow(
                    title = "Verify two words (SAS)",
                    subtitle = "Confirm matching security words before saving",
                    checked = viewModel.confirmSas,
                    onCheckedChange = { viewModel.confirmSas = it },
                )
                OptionSwitchRow(
                    title = "Force relay",
                    subtitle = "Skip LAN discovery and transfer via public relay",
                    checked = viewModel.disableLocal,
                    onCheckedChange = { viewModel.disableLocal = it },
                )
                OptionSwitchRow(
                    title = "Force LAN",
                    subtitle = "Only use direct local-network connections (no internet relay)",
                    checked = viewModel.onlyLocal,
                    onCheckedChange = { viewModel.onlyLocal = it },
                )
                if (viewModel.disableLocal) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                    CustomRelaySettings(viewModel)
                }
            }
        }
    }

    if (!viewModel.downloadsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        TextButton(
            onClick = {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                )
                try {
                    context.startActivity(intent)
                } catch (e: Exception) {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Allow access to the Downloads folder")
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "Received files",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        if (receivedFiles.isNotEmpty()) {
            Text(
                text = "${receivedFiles.size}",
                style = MaterialTheme.typography.labelMedium.merge(TabularMonospaceStyle),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (receivedFiles.isEmpty()) {
        EmptyStateCard(
            iconRes = R.drawable.ic_download,
            title = "No received files yet",
            subtitle = "Files you receive are saved in the app Crocs folder. Tap any file here to share or save it.",
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            receivedFiles.forEach { file ->
                ReceivedFileRow(
                    file = file,
                    onOpen = { onOpenFile(file) },
                    onShowInFolder = { onShowFolder(file) },
                    onDelete = { pendingDelete = file },
                )
            }
        }
    }
}

private fun shareCodeLink(context: Context, code: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "https://getcroc.com/?code=$code")
    }
    context.startActivity(Intent.createChooser(intent, "Share transfer link…"))
}

private fun localIpv4(): String? = try {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull()
        ?.hostAddress
} catch (e: Exception) {
    null
}

private fun openFile(context: Context, file: File) {
    val uri: Uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file,
    )
    val mime = MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(file.extension.lowercase(Locale.ROOT)) ?: "*/*"
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No app can open ${file.name}", Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Toast.makeText(context, "Could not open ${file.name}", Toast.LENGTH_SHORT).show()
    }
}

private fun showInFolder(context: Context, file: File) {
    val folder = file.parentFile ?: return
    val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    val documentUri = DownloadsSupport.documentUriFor(folder, downloads)
    if (documentUri != null) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(documentUri), "vnd.android.document/directory")
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(documentUri))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
            return
        } catch (e: Exception) {
            // Fall through to a plain file-manager view of the folder.
        }
    }
    Toast.makeText(context, folder.absolutePath, Toast.LENGTH_LONG).show()
}
