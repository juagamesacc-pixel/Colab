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
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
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
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import com.jua.colab.ui.components.AccountSessionSwitcherSheet
import com.jua.colab.ui.components.DownloadManagerModal
import com.jua.colab.ui.components.ExecutionApprovalDialog
import com.jua.colab.ui.components.HardwarePickerBottomSheet
import com.jua.colab.ui.screens.AuthOnboardingScreen
import com.jua.colab.ui.screens.FilesScreen
import com.jua.colab.ui.screens.McpBridgeScreen
import com.jua.colab.ui.screens.NotebookWorkspaceScreen
import com.jua.colab.ui.screens.TerminalScreen
import com.jua.colab.ui.components.AmbientBackground
import com.jua.colab.ui.components.GlowDot
import com.jua.colab.ui.theme.BrandBrush
import com.jua.colab.ui.theme.OnBrandGradient
import com.jua.colab.ui.theme.ColabMcpTheme
import com.jua.colab.ui.theme.McpCyan
import com.jua.colab.ui.theme.StatusGreen
import com.jua.colab.ui.theme.NeonStatusRed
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
    val showAccountsSheet by viewModel.showAccountsSheet.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val activeTab by viewModel.activeTab.collectAsStateWithLifecycle()
    val showHardwareSheet by viewModel.showHardwareSheet.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val accountStatus by viewModel.accountStatus.collectAsStateWithLifecycle()
    val knownGmails by viewModel.knownGmails.collectAsStateWithLifecycle()
    val desktopOAuthConfig by viewModel.desktopOAuthConfig.collectAsStateWithLifecycle()
    val selectedGmail by viewModel.selectedGmail.collectAsStateWithLifecycle()
    val isAddingAccount by viewModel.isAddingAccount.collectAsStateWithLifecycle()
    val isAuthenticating by viewModel.isAuthenticating.collectAsStateWithLifecycle()
    val authSetupError by viewModel.authSetupError.collectAsStateWithLifecycle()
    val lastSavedAccountEmail by viewModel.lastSavedAccountEmail.collectAsStateWithLifecycle()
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

    val openMultipleDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        uris.forEach { uri ->
            val name = resolveFileName(context, uri) ?: "upload_${System.currentTimeMillis()}"
            viewModel.uploadUriToVm(uri, name)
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
            containerColor = Color.Transparent,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .imePadding()
                ) { snackbarData ->
                    Snackbar(
                        snackbarData = snackbarData,
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            },
            contentWindowInsets = WindowInsets(0)
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                AmbientBackground {
                AuthOnboardingScreen(
                    accountStatus = accountStatus,
                    sessions = sessions,
                    knownGmails = knownGmails,
                    selectedGmail = selectedGmail,
                    isAddingAccount = isAddingAccount,
                    isAuthenticating = isAuthenticating,
                    authSetupError = authSetupError,
                    lastSavedAccountEmail = lastSavedAccountEmail,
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
                    onSwitchSession = { sessionId -> viewModel.switchSession(sessionId, closeAuthScreen = false) },
                    onAddAnotherAccount = viewModel::openAddAccountScreen,
                    onContinueToWorkspace = viewModel::enterWorkspace
                )
                }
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

        AmbientBackground {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.imePadding()
                ) { snackbarData ->
                    Snackbar(
                        snackbarData = snackbarData,
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent
                    ),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(BrandBrush),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Code,
                                    contentDescription = null,
                                    tint = OnBrandGradient,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                var titleWidthPx by remember { mutableIntStateOf(0) }
                                Text(
                                    text = "Colab MCP",
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.onSizeChanged { size -> titleWidthPx = size.width }
                                )
                                RuntimeStatusDash(runtimeState = runtimeState, titleWidthPx = titleWidthPx)
                            }
                        }
                    },
                    actions = {
                        AccountSwitcherChip(
                            activeEmail = accountStatus.email,
                            activeHasVm = runtimeState is RuntimeSessionState.Connected,
                            sessionCount = sessions.size,
                            connectedVmCount = sessions.count { it.runtimeState is RuntimeSessionState.Connected },
                            onClick = { viewModel.setShowAccountsSheet(true) }
                        )
                        Spacer(Modifier.width(6.dp))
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
                    FloatingGlassNavBar(
                        activeTab = activeTab,
                        onSelect = viewModel::selectTab
                    )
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
                    NavigationRail(containerColor = Color.Transparent) {
                        WorkspaceTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = activeTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = { TabIcon(tab) },
                                label = { Text(tab.label) },
                                colors = NavigationRailItemDefaults.colors(
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                ),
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
                            onOpenItem = { viewModel.openRemoteFile(it) },
                            onDownloadItem = startDownloadWithPermissionCheck,
                            onDeleteItem = { viewModel.deleteRemoteFile(it.path) },
                            onUploadFile = { openDocumentLauncher.launch(arrayOf("*/*")) },
                            onDismissPreview = viewModel::dismissFilePreview,
                            onMountDrive = viewModel::mountGoogleDrive,
                            onOpenDownloadManager = { viewModel.setShowDownloadManager(true) },
                            onDeleteItems = { items -> viewModel.deleteRemoteFiles(items.map { it.path }) },
                            onUploadMultipleFiles = { openMultipleDocumentLauncher.launch(arrayOf("*/*")) },
                            onCreateDirectory = viewModel::createRemoteDirectory,
                            onCreateFile = viewModel::createRemoteFile,
                            onCreateNotebookFile = viewModel::createRemoteNotebook,
                            onRenameItem = { item, newPath -> viewModel.renameRemoteFile(item.path, newPath) },
                            onCopyItemTo = { item, destDir -> viewModel.copyRemoteFileTo(item.path, destDir) },
                            onMoveItemTo = { item, destDir -> viewModel.moveRemoteFileTo(item.path, destDir) },
                            onFetchDirectory = viewModel::fetchDirectory,
                            onSavePreviewFile = viewModel::saveRemoteFile,
                            onZipItem = viewModel::zipRemoteItem,
                            onUnzipItem = viewModel::unzipRemoteItem,
                            onFetchFolderSize = viewModel::fetchFolderSize,
                            onShowMessage = viewModel::notifyMessage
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
    }

    if (showAccountsSheet) {
        AccountSessionSwitcherSheet(
            sessions = sessions,
            onSwitchSession = viewModel::switchSession,
            onAddAccount = viewModel::openAddAccountScreen,
            onRemoveAccount = viewModel::removeAccount,
            onDismiss = { viewModel.setShowAccountsSheet(false) }
        )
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
            onPauseDownload = viewModel::pauseDownload,
            onResumeDownload = viewModel::resumeDownload,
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
private fun FloatingGlassNavBar(
    activeTab: WorkspaceTab,
    onSelect: (WorkspaceTab) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(30.dp),
            color = scheme.surface.copy(alpha = if (dark) 0.62f else 0.88f),
            contentColor = scheme.onSurface,
            border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.55f)),
            shadowElevation = 10.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                WorkspaceTab.entries.forEach { tab ->
                    val selected = activeTab == tab
                    val contentColor by animateColorAsState(
                        targetValue = if (selected) OnBrandGradient else scheme.onSurfaceVariant,
                        label = "nav_tab_color_${tab.name}"
                    )
                    Surface(
                        onClick = { onSelect(tab) },
                        shape = RoundedCornerShape(24.dp),
                        color = Color.Transparent,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("nav_tab_${tab.name.lowercase()}")
                    ) {
                        Box(
                            modifier = Modifier.background(
                                if (selected) BrandBrush
                                else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent))
                            ),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(vertical = 7.dp)
                            ) {
                                TabIcon(tab, tint = contentColor)
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = contentColor,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TabIcon(tab: WorkspaceTab, tint: Color = Color.Unspecified) {
    val icon = when (tab) {
        WorkspaceTab.NOTEBOOK -> Icons.Default.Code
        WorkspaceTab.FILES -> Icons.Default.Folder
        WorkspaceTab.TERMINAL -> Icons.Default.Terminal
        WorkspaceTab.MCP_BRIDGE -> Icons.Default.Hub
    }
    Icon(icon, contentDescription = tab.label, tint = tint)
}

@Composable
private fun AccountSwitcherChip(
    activeEmail: String?,
    activeHasVm: Boolean,
    sessionCount: Int,
    connectedVmCount: Int,
    onClick: () -> Unit
) {
    val cleanEmail = activeEmail?.trim().orEmpty()
    val initial = cleanEmail.firstOrNull()?.uppercase() ?: "G"
    val shortName = cleanEmail.substringBefore("@").takeIf { it.isNotBlank() }?.take(8) ?: "Acct"
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.testTag("account_switcher_chip")
    ) {
        Row(
            modifier = Modifier.padding(start = 6.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(modifier = Modifier.size(20.dp)) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(BrandBrush),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = initial,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
                if (activeHasVm) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .align(Alignment.BottomEnd)
                            .clip(CircleShape)
                            .background(StatusGreen)
                    )
                }
            }
            Spacer(Modifier.width(5.dp))
            Text(
                text = if (sessionCount > 1) "$shortName · $sessionCount" else shortName,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (connectedVmCount > 1) StatusGreen else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = "Switch account",
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Single dash signal under the "Colab MCP" title, slightly narrower than the
 * title text itself. Average green = connected, neon red = disconnected/error,
 * grey + pulsing = provisioning.
 */
@Composable
private fun RuntimeStatusDash(runtimeState: RuntimeSessionState, titleWidthPx: Int) {
    val isProvisioning = runtimeState is RuntimeSessionState.Provisioning
    val statusLabel = when (runtimeState) {
        is RuntimeSessionState.Connected -> "Runtime connected"
        is RuntimeSessionState.Provisioning -> "Provisioning runtime"
        is RuntimeSessionState.Error -> "Runtime error"
        RuntimeSessionState.Disconnected -> "No runtime connected"
    }
    val dashColor = when (runtimeState) {
        is RuntimeSessionState.Connected -> StatusGreen
        is RuntimeSessionState.Provisioning -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> NeonStatusRed
    }
    val pulseTransition = rememberInfiniteTransition(label = "runtime_dash_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "runtime_dash_pulse_alpha"
    )
    val dashWidth = with(LocalDensity.current) { (titleWidthPx * 0.85f).toDp() }
    Box(
        modifier = Modifier
            .padding(top = 5.dp, bottom = 1.dp)
            .width(dashWidth)
            .height(3.dp)
            .clip(RoundedCornerShape(50))
            .background(dashColor.copy(alpha = if (isProvisioning) pulseAlpha else 1f))
            .semantics { contentDescription = statusLabel }
    )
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
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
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
        shape = RoundedCornerShape(999.dp),
        color = bgColor,
        border = BorderStroke(
            1.dp,
            if (isRunning) McpCyan.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier.testTag("mcp_live_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlowDot(color = dotColor, size = 6.dp)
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
