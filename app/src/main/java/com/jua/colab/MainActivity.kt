package com.jua.colab

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jua.colab.domain.model.ActorSource
import com.jua.colab.domain.model.McpServerState
import com.jua.colab.domain.model.RemoteFileItem
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.domain.model.WorkspaceEvent
import com.jua.colab.ui.MainViewModel
import com.jua.colab.ui.WorkspaceTab
import com.jua.colab.ui.components.DownloadManagerModal
import com.jua.colab.ui.components.ExecutionApprovalDialog
import com.jua.colab.ui.components.HardwarePickerBottomSheet
import com.jua.colab.ui.screens.AuthOnboardingScreen
import com.jua.colab.ui.screens.FilesScreen
import com.jua.colab.ui.screens.McpBridgeScreen
import com.jua.colab.ui.screens.NotebookWorkspaceScreen
import com.jua.colab.ui.screens.TerminalScreen
import com.jua.colab.ui.theme.ColabMcpTheme
import com.jua.colab.ui.theme.McpCyan
import com.jua.colab.ui.theme.StatusGreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val useNavRail = windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact
            val prefs by viewModel.preferences.collectAsStateWithLifecycle()

            ColabMcpTheme(darkTheme = prefs.darkTheme) {
                ColabMcpApp(
                    viewModel = viewModel,
                    useNavRail = useNavRail
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColabMcpApp(
    viewModel: MainViewModel,
    useNavRail: Boolean
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val uiScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val showAuth by viewModel.showAuthScreen.collectAsStateWithLifecycle()
    val activeTab by viewModel.activeTab.collectAsStateWithLifecycle()
    val showHardwareSheet by viewModel.showHardwareSheet.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val accountStatus by viewModel.accountStatus.collectAsStateWithLifecycle()
    val knownGmails by viewModel.knownGmails.collectAsStateWithLifecycle()
    val desktopOAuthConfig by viewModel.desktopOAuthConfig.collectAsStateWithLifecycle()
    val selectedGmail by viewModel.selectedGmail.collectAsStateWithLifecycle()
    val isAuthenticating by viewModel.isAuthenticating.collectAsStateWithLifecycle()
    val authSetupError by viewModel.authSetupError.collectAsStateWithLifecycle()
    val notebook by viewModel.notebook.collectAsStateWithLifecycle()
    val runtimeState by viewModel.runtimeState.collectAsStateWithLifecycle()
    val runtimeSpecs by viewModel.runtimeSpecs.collectAsStateWithLifecycle()
    val remoteRuntimes by viewModel.remoteRuntimes.collectAsStateWithLifecycle()
    val files by viewModel.files.collectAsStateWithLifecycle()
    val currentDir by viewModel.currentDirectory.collectAsStateWithLifecycle()
    val filePreview by viewModel.previewFileContent.collectAsStateWithLifecycle()
    val terminalLines by viewModel.terminalLines.collectAsStateWithLifecycle()
    val terminalStatus by viewModel.terminalConnectionStatus.collectAsStateWithLifecycle()
    val isKernelReconnecting by viewModel.isKernelReconnecting.collectAsStateWithLifecycle()
    val mcpServerState by viewModel.mcpServerState.collectAsStateWithLifecycle()
    val tunnelState by viewModel.tunnelState.collectAsStateWithLifecycle()
    val auditLogs by viewModel.auditLogs.collectAsStateWithLifecycle()
    val pendingApproval by viewModel.pendingApproval.collectAsStateWithLifecycle()
    val refreshingCellIds by viewModel.refreshingCellIds.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val showDownloadManager by viewModel.showDownloadManager.collectAsStateWithLifecycle()

    var latestAgentEvent by remember { mutableStateOf<WorkspaceEvent?>(null) }
    var mcpPulseActive by remember { mutableStateOf(false) }
    var pendingDownloadItem by remember { mutableStateOf<RemoteFileItem?>(null) }

    val chooseGmailLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.handleChosenGmailResult(result.data)
        }
    }

    val playServicesAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.handlePlayServicesAuthResult(result.data)
    }

    val oauthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.handleOAuthResult(result.data)
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            val name = resolveFileName(context, it) ?: "upload_${System.currentTimeMillis()}"
            viewModel.uploadUriToVm(it, name)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.startMcpService()
    }

    val downloadNotificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        pendingDownloadItem?.let { item ->
            pendingDownloadItem = null
            viewModel.downloadRemoteFile(item)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.uiMessages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.workspaceEvents.collect { ev ->
            latestAgentEvent = ev
            if (ev.actor == ActorSource.MCP_AGENT) {
                mcpPulseActive = true
                delay(1200L)
                mcpPulseActive = false
            }
        }
    }

    val openBrowserUrl: (String) -> Unit = { url ->
        val uri = Uri.parse(url)
        runCatching {
            CustomTabsIntent.Builder().build().launchUrl(context, uri)
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            }.onFailure {
                uiScope.launch {
                    snackbarHostState.showSnackbar("No browser found to open URL")
                }
            }
        }
    }

    if (showAuth) {
        Scaffold(
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .imePadding()
                )
            },
            contentWindowInsets = WindowInsets(0)
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                AuthOnboardingScreen(
                    accountStatus = accountStatus,
                    knownGmails = knownGmails,
                    selectedGmail = selectedGmail,
                    isAuthenticating = isAuthenticating,
                    authSetupError = authSetupError,
                    appPackageName = viewModel.appPackageName,
                    appSigningSha1 = viewModel.appSigningSha1,
                    initialClientId = prefs.oauthClientId,
                    initialQuotaProject = prefs.gcpQuotaProject,
                    desktopOAuthConfig = desktopOAuthConfig,
                    onSelectGmail = viewModel::selectGmail,
                    onPickDeviceGmail = {
                        runCatching {
                            chooseGmailLauncher.launch(viewModel.buildChooseGmailIntent())
                        }.onFailure {
                            uiScope.launch {
                                snackbarHostState.showSnackbar("No Google Account chooser available. Tap 'Enter Gmail' instead.")
                            }
                        }
                    },
                    onLoginWithSelectedGmail = {
                        val hostActivity = activity
                        if (hostActivity == null) {
                            uiScope.launch {
                                snackbarHostState.showSnackbar("Unable to locate host Activity for sign-in.")
                            }
                            return@AuthOnboardingScreen
                        }
                        viewModel.loginWithSelectedGmail(
                            activity = hostActivity,
                            onNeedsResolution = { pendingIntent ->
                                runCatching {
                                    playServicesAuthLauncher.launch(
                                        IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                                    )
                                }.onFailure { err ->
                                    uiScope.launch {
                                        snackbarHostState.showSnackbar(err.message ?: "Unable to launch Google sign-in dialog.")
                                    }
                                }
                            },
                            onLaunchAppAuthFallback = { appAuthIntent ->
                                runCatching {
                                    oauthLauncher.launch(appAuthIntent)
                                }.onFailure { err ->
                                    uiScope.launch {
                                        snackbarHostState.showSnackbar(err.message ?: "No browser available for OAuth sign-in.")
                                    }
                                }
                            },
                            onLaunchBrowserUrl = openBrowserUrl
                        )
                    },
                    onCancelAuth = viewModel::cancelActiveAuth,
                    onSaveDesktopOAuthConfig = viewModel::saveDesktopOAuthConfig,
                    onSignInDesktopLoopback = { cid, secret ->
                        viewModel.signInWithDesktopLoopback(cid, secret, openBrowserUrl)
                    },
                    onImportRefreshCredentials = { refresh, cid, secret, email, onDone ->
                        viewModel.importPersistentRefreshCredentials(refresh, cid, secret, email, onDone)
                    },
                    onImportOAuthJsonText = { rawJson, email, onLoaded ->
                        viewModel.importOAuthJson(rawJson, email, openBrowserUrl, onLoaded)
                    },
                    onImportOAuthJsonUri = { uri, email, onLoaded ->
                        viewModel.importOAuthJsonFromUri(uri, email, openBrowserUrl, onLoaded)
                    },
                    onSaveOAuthConfig = viewModel::saveOAuthConfig,
                    onSaveAndSignInOAuth = { cid, qp ->
                        viewModel.saveAndSignInWithOAuthClient(cid, qp) { appAuthIntent ->
                            runCatching {
                                oauthLauncher.launch(appAuthIntent)
                            }.onFailure { err ->
                                uiScope.launch {
                                    snackbarHostState.showSnackbar(err.message ?: "No browser available for OAuth sign-in.")
                                }
                            }
                        }
                    },
                    onDismissAuthSetupError = viewModel::dismissAuthSetupError,
                    onShowMessage = { msg ->
                        uiScope.launch { snackbarHostState.showSnackbar(msg) }
                    },
                    onApplyManualToken = viewModel::applyManualAccessToken,
                    onRefreshSubscription = viewModel::refreshAccount,
                    onSignOut = viewModel::signOut,
                    onContinueToWorkspace = viewModel::enterWorkspace
                )
            }
        }
    } else {
        val startMcpWithPermissionCheck = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.startMcpService()
            }
        }

        val startDownloadWithPermissionCheck: (RemoteFileItem) -> Unit = { item ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                pendingDownloadItem = item
                downloadNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.downloadRemoteFile(item)
            }
        }

        Scaffold(
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.imePadding()
                )
            },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    title = {
                        Text(
                            text = "Colab MCP",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        RuntimeStatusChip(
                            runtimeState = runtimeState,
                            onClick = { viewModel.setShowHardwareSheet(true) }
                        )
                        Spacer(Modifier.width(6.dp))
                        McpLivePill(
                            mcpServerState = mcpServerState,
                            pulseActive = mcpPulseActive,
                            onClick = { viewModel.selectTab(WorkspaceTab.MCP_BRIDGE) }
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                )
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar {
                        WorkspaceTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = activeTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = { TabIcon(tab) },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
            ) {
                if (useNavRail) {
                    NavigationRail {
                        WorkspaceTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = activeTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = { TabIcon(tab) },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag("nav_rail_${tab.name.lowercase()}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when (activeTab) {
                        WorkspaceTab.NOTEBOOK -> NotebookWorkspaceScreen(
                            notebook = notebook,
                            runtimeState = runtimeState,
                            isKernelReconnecting = isKernelReconnecting,
                            followAgent = prefs.followAgent,
                            latestAgentEvent = latestAgentEvent,
                            onToggleFollowAgent = viewModel::setFollowAgent,
                            onOpenHardwareSheet = { viewModel.setShowHardwareSheet(true) },
                            onDismissRuntimeError = viewModel::dismissRuntimeError,
                            onAddCell = viewModel::addCell,
                            onUpdateCell = viewModel::updateCellSource,
                            onDeleteCell = viewModel::deleteCell,
                            onMoveCell = viewModel::moveCell,
                            onClearOutputs = viewModel::clearCellOutputs,
                            onRunCell = viewModel::runCell,
                            onRunAll = viewModel::runAllCells,
                            onInterruptKernel = viewModel::interruptKernel,
                            onRestartKernel = viewModel::restartKernel,
                            onSaveNotebook = viewModel::saveNotebook,
                            onNewNotebook = viewModel::createNewNotebook,
                            onSendCellInput = viewModel::sendCellInput,
                            refreshingCellIds = refreshingCellIds,
                            onRefreshCellOutput = viewModel::refreshCellOutput,
                            needsReauth = accountStatus.needsReauth,
                            onOpenAuthSettings = viewModel::openAuthScreen
                        )

                        WorkspaceTab.FILES -> FilesScreen(
                            files = files,
                            currentDirectory = currentDir,
                            runtimeState = runtimeState,
                            previewFileContent = filePreview,
                            downloads = downloads,
                            onRefresh = viewModel::listFiles,
                            onOpenItem = { viewModel.openRemoteFile(it.path, it.type) },
                            onDownloadItem = startDownloadWithPermissionCheck,
                            onDeleteItem = { viewModel.deleteRemoteFile(it.path) },
                            onUploadFile = { openDocumentLauncher.launch(arrayOf("*/*")) },
                            onDismissPreview = viewModel::dismissFilePreview,
                            onMountDrive = viewModel::mountGoogleDrive,
                            onOpenDownloadManager = { viewModel.setShowDownloadManager(true) }
                        )

                        WorkspaceTab.TERMINAL -> TerminalScreen(
                            lines = terminalLines,
                            runtimeState = runtimeState,
                            terminalStatus = terminalStatus,
                            onEnsureConnected = viewModel::ensureTerminalConnected,
                            onSendInput = viewModel::sendTerminalInput,
                            onClearScreen = viewModel::clearTerminalScreen,
                            onRestartTerminal = viewModel::restartTerminalPty,
                            onResizeTerminal = viewModel::resizeTerminalPty
                        )

                        WorkspaceTab.MCP_BRIDGE -> McpBridgeScreen(
                            preferences = prefs,
                            mcpServerState = mcpServerState,
                            tunnelState = tunnelState,
                            auditLogs = auditLogs,
                            onStartService = startMcpWithPermissionCheck,
                            onStopService = viewModel::stopMcpService,
                            onRestartTunnel = viewModel::restartTunnel,
                            onRegenerateToken = viewModel::regenerateBearerToken,
                            onToggleTunnel = viewModel::setMcpTunnelEnabled,
                            onToggleMcpRequireAuth = viewModel::setMcpRequireAuth,
                            onToggleFollowAgent = viewModel::setFollowAgent,
                            onToggleConfirmExecution = viewModel::setConfirmExecution,
                            onToggleDarkTheme = viewModel::setDarkTheme,
                            onClearAuditLogs = viewModel::clearAuditLogs,
                            onOpenAccountSettings = viewModel::openAuthScreen,
                            onShowMessage = viewModel::notifyMessage
                        )
                    }
                }
            }
        }
    }

    if (showHardwareSheet) {
        HardwarePickerBottomSheet(
            runtimeSpecs = runtimeSpecs,
            runtimeState = runtimeState,
            isSignedIn = accountStatus.isSignedIn,
            needsReauth = accountStatus.needsReauth,
            remoteRuntimes = remoteRuntimes,
            onSelectSpec = { spec -> viewModel.provisionRuntime(spec.accelerator, spec.variant, spec.shape) },
            onAttachRuntime = viewModel::attachToRemoteRuntime,
            onTerminateRemoteRuntime = viewModel::terminateRemoteRuntime,
            onRefreshRemoteRuntimes = viewModel::refreshRemoteRuntimes,
            onDisconnect = viewModel::disconnectRuntime,
            onOpenSignIn = viewModel::openAuthScreen,
            onDismiss = { viewModel.setShowHardwareSheet(false) }
        )
    }

    pendingApproval?.let { approval ->
        ExecutionApprovalDialog(
            approval = approval,
            onApprove = { viewModel.resolveExecutionApproval(approval.id, true) },
            onDeny = { viewModel.resolveExecutionApproval(approval.id, false) }
        )
    }

    if (showDownloadManager) {
        DownloadManagerModal(
            downloads = downloads,
            onDismiss = { viewModel.setShowDownloadManager(false) },
            onCancelDownload = viewModel::cancelDownload,
            onRetryDownload = viewModel::retryDownload,
            onRemoveDownload = viewModel::removeDownload,
            onClearFinished = viewModel::clearFinishedDownloads,
            onOpenDownloadedFile = { task ->
                val uriStr = task.localUri
                if (uriStr.isNullOrBlank()) {
                    viewModel.notifyMessage("File location unavailable")
                } else {
                    val uri = Uri.parse(uriStr)
                    val ext = task.fileName.substringAfterLast('.', "").lowercase()
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(intent, "Open ${task.fileName}"))
                    }.onFailure {
                        viewModel.notifyMessage("Saved in ${task.localDisplayPath ?: "Downloads/ColabMCP"}")
                    }
                }
            }
        )
    }
}

@Composable
private fun TabIcon(tab: WorkspaceTab) {
    val icon = when (tab) {
        WorkspaceTab.NOTEBOOK -> Icons.Default.Code
        WorkspaceTab.FILES -> Icons.Default.Folder
        WorkspaceTab.TERMINAL -> Icons.Default.Terminal
        WorkspaceTab.MCP_BRIDGE -> Icons.Default.Hub
    }
    Icon(icon, contentDescription = tab.label)
}

@Composable
private fun RuntimeStatusChip(
    runtimeState: RuntimeSessionState,
    onClick: () -> Unit
) {
    val (label, dotColor) = when (runtimeState) {
        is RuntimeSessionState.Connected -> runtimeState.runtime.label to StatusGreen
        is RuntimeSessionState.Provisioning -> "Provisioning..." to MaterialTheme.colorScheme.primary
        is RuntimeSessionState.Error -> "Runtime Err" to MaterialTheme.colorScheme.error
        RuntimeSessionState.Disconnected -> "Connect VM" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.testTag("runtime_status_chip")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (runtimeState is RuntimeSessionState.Provisioning) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(10.dp))
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun McpLivePill(
    mcpServerState: McpServerState,
    pulseActive: Boolean,
    onClick: () -> Unit
) {
    val isRunning = mcpServerState is McpServerState.Running
    val bgColor by animateColorAsState(
        targetValue = when {
            pulseActive -> McpCyan.copy(alpha = 0.28f)
            isRunning -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        label = "mcp_pill_bg"
    )
    val dotColor = if (isRunning) McpCyan else MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
        modifier = Modifier.testTag("mcp_live_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = if (isRunning) "MCP" else "MCP Off",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (isRunning) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun resolveFileName(context: Context, uri: android.net.Uri): String? {
    return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
    }
}
