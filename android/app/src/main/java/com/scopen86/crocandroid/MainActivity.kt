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
    val copyError by viewModel.copyError.collectAsState()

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

    LaunchedEffect(copyError) {
        copyError?.let { error ->
            snackbarHostState.showSnackbar(error)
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
    if (showAbout) {
        AboutDialog(
            outDirPath = remember { viewModel.outDir().absolutePath },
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
                            )
                        )
                    },
                    onShareFile = { file -> shareFile(context, file) },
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
            }
        }

        Button(
            onClick = onSend,
            enabled = selectedFiles.isNotEmpty(),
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
private fun ReceiveScreen(
    viewModel: MainViewModel,
    receivedFiles: List<File>,
    running: Boolean,
    onReceive: () -> Unit,
    onShareFile: (File) -> Unit,
) {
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
                        onDone = { if (viewModel.receiveCode.isNotBlank()) onReceive() },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = onReceive,
                    enabled = viewModel.receiveCode.isNotBlank(),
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
            }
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
                    onShare = { onShareFile(file) },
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
