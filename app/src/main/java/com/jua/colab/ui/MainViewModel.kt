package com.jua.colab.ui

import android.accounts.AccountManager
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jua.colab.ColabMcpApplication
import com.jua.colab.data.auth.PlayServicesAuthOutcome
import com.jua.colab.data.local.AppPreferences
import com.jua.colab.domain.model.ActiveRuntime
import com.jua.colab.domain.model.ActorSource
import com.jua.colab.domain.model.CellType
import com.jua.colab.domain.model.DownloadTask
import com.jua.colab.domain.model.McpServerState
import com.jua.colab.domain.model.RemoteFileItem
import com.jua.colab.domain.model.RuntimeSpec
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.service.ColabMcpForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class WorkspaceTab(val label: String) {
    NOTEBOOK("Notebook"),
    FILES("Files"),
    TERMINAL("Terminal"),
    MCP_BRIDGE("MCP Bridge")
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ColabMcpApplication
    val engine = app.workspaceEngine
    private val prefsRepo = app.preferencesRepository

    val preferences: StateFlow<AppPreferences> = prefsRepo.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppPreferences())

    val notebook = engine.notebook
    val runtimeState = engine.runtimeState
    val runtimeSpecs = engine.runtimeSpecs
    val remoteRuntimes = engine.remoteRuntimes
    val accountStatus = engine.accountStatus
    val knownGmails = engine.authRepository.knownGmails
    val desktopOAuthConfig = engine.authRepository.desktopOAuthConfig
    val files = engine.files
    val currentDirectory = engine.currentDirectory
    val terminalEntries = engine.terminalEntries
    val terminalLines = engine.terminalLines
    val terminalConnectionStatus = engine.terminalConnectionStatus
    val isKernelReconnecting = engine.isKernelReconnecting
    val mcpServerState = engine.mcpServerState
    val tunnelState = engine.tunnelState
    val auditLogs = engine.auditLogs
    val workspaceEvents = engine.workspaceEvents
    val pendingApproval = engine.pendingApproval
    val refreshingCellIds = engine.refreshingCellIds
    val downloads: StateFlow<List<DownloadTask>> = app.fileDownloadManager.downloads

    val appPackageName: String = application.packageName
    val appSigningSha1: String = engine.authRepository.getAppSigningSha1()

    private var loopbackAuthJob: Job? = null

    private val _selectedGmail = MutableStateFlow(
        engine.accountStatus.value.email
            ?: engine.authRepository.knownGmails.value.firstOrNull()
    )
    val selectedGmail: StateFlow<String?> = _selectedGmail.asStateFlow()

    private val _isAuthenticating = MutableStateFlow(false)
    val isAuthenticating: StateFlow<Boolean> = _isAuthenticating.asStateFlow()

    private val _authSetupError = MutableStateFlow<String?>(null)
    val authSetupError: StateFlow<String?> = _authSetupError.asStateFlow()

    private val _activeTab = MutableStateFlow(WorkspaceTab.NOTEBOOK)
    val activeTab: StateFlow<WorkspaceTab> = _activeTab.asStateFlow()

    private val _showAuthScreen = MutableStateFlow(!engine.accountStatus.value.isSignedIn)
    val showAuthScreen: StateFlow<Boolean> = _showAuthScreen.asStateFlow()

    private val _showHardwareSheet = MutableStateFlow(false)
    val showHardwareSheet: StateFlow<Boolean> = _showHardwareSheet.asStateFlow()

    private val _showDownloadManager = MutableStateFlow(false)
    val showDownloadManager: StateFlow<Boolean> = _showDownloadManager.asStateFlow()

    private val _previewFileContent = MutableStateFlow<Pair<String, String>?>(null)
    val previewFileContent: StateFlow<Pair<String, String>?> = _previewFileContent.asStateFlow()

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val uiMessages = _uiMessages.asSharedFlow()

    fun selectTab(tab: WorkspaceTab) {
        _activeTab.value = tab
        if (tab == WorkspaceTab.TERMINAL && engine.runtimeState.value is com.jua.colab.domain.model.RuntimeSessionState.Connected) {
            ensureTerminalConnected()
        }
    }

    fun openAuthScreen() {
        engine.authRepository.refreshKnownGmails()
        _showAuthScreen.value = true
    }

    fun enterWorkspace() {
        _showAuthScreen.value = false
    }

    fun setShowHardwareSheet(show: Boolean) {
        _showHardwareSheet.value = show
        if (show && engine.accountStatus.value.isSignedIn) {
            viewModelScope.launch {
                runCatching { engine.refreshAccountAndSpecs() }
                runCatching { engine.refreshRemoteRuntimes() }
            }
        }
    }

    fun dismissFilePreview() {
        _previewFileContent.value = null
    }

    fun setShowDownloadManager(show: Boolean) {
        _showDownloadManager.value = show
    }

    fun notifyMessage(message: String) {
        _uiMessages.tryEmit(message)
    }

    // --- Gmail Selection & Direct Auth ---

    fun selectGmail(email: String) {
        val clean = email.trim()
        if (clean.isBlank()) return
        engine.authRepository.rememberGmail(clean)
        _selectedGmail.value = clean
    }

    fun buildChooseGmailIntent(): Intent {
        return engine.authRepository.buildChooseGmailAccountIntent(_selectedGmail.value)
    }

    fun handleChosenGmailResult(data: Intent?) {
        val chosen = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (!chosen.isNullOrBlank()) {
            selectGmail(chosen)
        }
    }

    fun dismissAuthSetupError() {
        _authSetupError.value = null
    }

    fun loginWithSelectedGmail(
        activity: Activity,
        onNeedsResolution: (PendingIntent) -> Unit,
        onLaunchAppAuthFallback: (Intent) -> Unit,
        onLaunchBrowserUrl: (String) -> Unit
    ) {
        val status = accountStatus.value
        if (status.isSignedIn && status.hasRefreshToken && !status.needsReauth) {
            viewModelScope.launch {
                _isAuthenticating.value = true
                val refreshed = engine.authRepository.getValidAccessToken(forceRefresh = true)
                _isAuthenticating.value = false
                if (!refreshed.isNullOrBlank()) {
                    _uiMessages.tryEmit("Access token silently refreshed")
                    engine.refreshAccountAndSpecs()
                } else if (desktopOAuthConfig.value.clientId.isNotBlank()) {
                    signInWithDesktopLoopback(desktopOAuthConfig.value.clientId, null, onLaunchBrowserUrl)
                }
            }
            return
        }
        val email = _selectedGmail.value
        val desktopConfig = desktopOAuthConfig.value
        if (desktopConfig.clientId.isNotBlank()) {
            signInWithDesktopLoopback(desktopConfig.clientId, null, onLaunchBrowserUrl)
            return
        }
        val configuredClientId = preferences.value.oauthClientId.trim()
        viewModelScope.launch {
            _isAuthenticating.value = true
            _authSetupError.value = null
            when (val outcome = engine.authRepository.authorizeWithPlayServices(activity, email)) {
                is PlayServicesAuthOutcome.Authorized -> {
                    engine.authRepository.enrichProfileIfAuthorized(email)
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _showAuthScreen.value = false
                    _uiMessages.tryEmit("Signed in as ${outcome.email ?: "Google Account"}")
                    engine.refreshAccountAndSpecs()
                }
                is PlayServicesAuthOutcome.NeedsResolution -> {
                    _isAuthenticating.value = false
                    onNeedsResolution(outcome.pendingIntent)
                }
                is PlayServicesAuthOutcome.Failed -> {
                    _isAuthenticating.value = false
                    if (configuredClientId.isNotBlank()) {
                        onLaunchAppAuthFallback(
                            engine.authRepository.buildAuthorizationIntent(configuredClientId, email)
                        )
                    } else if (engine.authRepository.isUnregisteredOnApiConsole(outcome.error)) {
                        _authSetupError.value =
                            "Google Play Services rejected one-tap sign-in (UNREGISTERED_ON_API_CONSOLE). Use Persistent OAuth (Desktop Loopback or Refresh Token) below — no Play Services or SHA-1 needed."
                    } else {
                        _uiMessages.tryEmit(
                            outcome.error.message
                                ?: "Google sign-in unavailable on this device. Use Persistent OAuth below."
                        )
                    }
                }
            }
        }
    }

    fun signInWithDesktopLoopback(
        clientId: String,
        clientSecret: String?,
        onLaunchBrowserUrl: (String) -> Unit
    ) {
        val cleanClientId = clientId.trim()
        if (cleanClientId.isBlank()) {
            _uiMessages.tryEmit("Enter or import a Desktop OAuth Client ID first.")
            return
        }
        loopbackAuthJob?.cancel()
        engine.authRepository.cancelDesktopLoopback()
        loopbackAuthJob = viewModelScope.launch {
            _isAuthenticating.value = true
            _authSetupError.value = null
            engine.authRepository.authorizeWithDesktopLoopback(
                clientId = cleanClientId,
                clientSecret = clientSecret,
                loginHint = _selectedGmail.value,
                onLaunchAuthUrl = onLaunchBrowserUrl
            ).fold(
                onSuccess = { email ->
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _showAuthScreen.value = false
                    if (!email.isNullOrBlank()) _selectedGmail.value = email
                    _uiMessages.tryEmit("Persistent login active as ${email ?: "Google Account"}")
                    engine.refreshAccountAndSpecs()
                },
                onFailure = { err ->
                    _isAuthenticating.value = false
                    _uiMessages.tryEmit(err.message ?: "Desktop OAuth sign-in failed")
                }
            )
        }
    }

    fun cancelActiveAuth() {
        loopbackAuthJob?.cancel()
        loopbackAuthJob = null
        engine.authRepository.cancelDesktopLoopback()
        _isAuthenticating.value = false
    }

    fun saveDesktopOAuthConfig(clientId: String, clientSecret: String?, quotaProject: String) {
        engine.authRepository.saveDesktopOAuthConfig(clientId, clientSecret)
        viewModelScope.launch {
            prefsRepo.setOAuthConfig(preferences.value.oauthClientId, quotaProject)
            _uiMessages.tryEmit("Desktop OAuth credentials saved")
        }
    }

    fun importPersistentRefreshCredentials(
        refreshToken: String,
        clientId: String,
        clientSecret: String?,
        email: String?,
        onComplete: () -> Unit = {}
    ) {
        val chosenEmail = email?.takeIf { it.isNotBlank() } ?: _selectedGmail.value
        viewModelScope.launch {
            _isAuthenticating.value = true
            engine.authRepository.importPersistentRefreshCredentials(
                refreshToken = refreshToken,
                clientId = clientId,
                clientSecret = clientSecret,
                emailHint = chosenEmail
            ).fold(
                onSuccess = { resolvedEmail ->
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _showAuthScreen.value = false
                    if (!resolvedEmail.isNullOrBlank()) _selectedGmail.value = resolvedEmail
                    _uiMessages.tryEmit("Persistent OAuth credentials verified & saved")
                    onComplete()
                    engine.refreshAccountAndSpecs()
                },
                onFailure = { err ->
                    _isAuthenticating.value = false
                    _uiMessages.tryEmit(err.message ?: "Failed to verify refresh token")
                }
            )
        }
    }

    fun importOAuthJson(
        rawJson: String,
        email: String?,
        onLaunchBrowserUrl: (String) -> Unit,
        onClientConfigLoaded: (clientId: String, hasSecret: Boolean) -> Unit
    ) {
        engine.authRepository.parseOAuthJson(rawJson).fold(
            onSuccess = { parsed ->
                viewModelScope.launch {
                    if (parsed.quotaProject.isNotBlank()) {
                        prefsRepo.setOAuthConfig(preferences.value.oauthClientId, parsed.quotaProject)
                    }
                    if (parsed.refreshToken.isNotBlank()) {
                        importPersistentRefreshCredentials(
                            refreshToken = parsed.refreshToken,
                            clientId = parsed.clientId.ifBlank { desktopOAuthConfig.value.clientId },
                            clientSecret = parsed.clientSecret.takeIf { it.isNotBlank() },
                            email = email
                        )
                    } else {
                        engine.authRepository.saveDesktopOAuthConfig(
                            clientId = parsed.clientId,
                            clientSecret = parsed.clientSecret.takeIf { it.isNotBlank() },
                            tokenUri = parsed.tokenUri
                        )
                        onClientConfigLoaded(parsed.clientId, parsed.clientSecret.isNotBlank())
                        _uiMessages.tryEmit("OAuth Client JSON imported. Launching browser sign-in...")
                        signInWithDesktopLoopback(parsed.clientId, parsed.clientSecret, onLaunchBrowserUrl)
                    }
                }
            },
            onFailure = { err ->
                _uiMessages.tryEmit(err.message ?: "Invalid OAuth JSON file")
            }
        )
    }

    fun importOAuthJsonFromUri(
        uri: Uri,
        email: String?,
        onLaunchBrowserUrl: (String) -> Unit,
        onClientConfigLoaded: (clientId: String, hasSecret: Boolean) -> Unit
    ) {
        viewModelScope.launch {
            val content = withContext(Dispatchers.IO) {
                app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }
            if (content.isNullOrBlank()) {
                _uiMessages.tryEmit("Unable to read selected JSON file")
                return@launch
            }
            importOAuthJson(content, email, onLaunchBrowserUrl, onClientConfigLoaded)
        }
    }

    fun saveAndSignInWithOAuthClient(
        clientId: String,
        quotaProject: String,
        onLaunchAppAuth: (Intent) -> Unit
    ) {
        val cleanClientId = clientId.trim()
        if (cleanClientId.isBlank()) {
            _uiMessages.tryEmit("Paste an Android OAuth Client ID first.")
            return
        }
        viewModelScope.launch {
            prefsRepo.setOAuthConfig(cleanClientId, quotaProject)
            _authSetupError.value = null
            onLaunchAppAuth(
                engine.authRepository.buildAuthorizationIntent(cleanClientId, _selectedGmail.value)
            )
        }
    }

    fun handlePlayServicesAuthResult(data: Intent?) {
        viewModelScope.launch {
            _isAuthenticating.value = true
            engine.authRepository.handleAuthorizationClientResult(data, _selectedGmail.value).fold(
                onSuccess = { email ->
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _showAuthScreen.value = false
                    _uiMessages.tryEmit("Signed in as ${email ?: "Google Account"}")
                    engine.refreshAccountAndSpecs()
                },
                onFailure = { err ->
                    _isAuthenticating.value = false
                    if (engine.authRepository.isUnregisteredOnApiConsole(err)) {
                        _authSetupError.value =
                            "Google Play Services rejected one-tap sign-in (UNREGISTERED_ON_API_CONSOLE). Use an Android OAuth Client ID or paste an access token below."
                    } else {
                        _uiMessages.tryEmit(err.message ?: "Google Sign-In cancelled")
                    }
                }
            )
        }
    }

    fun buildGoogleSignInIntent(clientId: String): Intent {
        return engine.authRepository.buildAuthorizationIntent(clientId, _selectedGmail.value)
    }

    fun handleOAuthResult(data: Intent?) {
        viewModelScope.launch {
            _isAuthenticating.value = true
            engine.authRepository.handleAuthorizationResult(data).fold(
                onSuccess = {
                    engine.authRepository.enrichProfileIfAuthorized(_selectedGmail.value)
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _showAuthScreen.value = false
                    _uiMessages.tryEmit("Signed in with Google OAuth")
                    engine.refreshAccountAndSpecs()
                },
                onFailure = { err ->
                    _isAuthenticating.value = false
                    _uiMessages.tryEmit(err.message ?: "Google Sign-In failed")
                }
            )
        }
    }

    fun applyManualAccessToken(token: String, email: String?) {
        val chosenEmail = email?.takeIf { it.isNotBlank() } ?: _selectedGmail.value
        engine.authRepository.setManualAccessToken(token, chosenEmail)
        _authSetupError.value = null
        _showAuthScreen.value = false
        viewModelScope.launch {
            engine.authRepository.syncManualTokenExpiry()
            engine.refreshAccountAndSpecs()
        }
        _uiMessages.tryEmit("Access token updated")
    }

    fun saveOAuthConfig(clientId: String, quotaProject: String) {
        viewModelScope.launch {
            prefsRepo.setOAuthConfig(clientId, quotaProject)
            _uiMessages.tryEmit("OAuth & quota project config saved")
        }
    }

    fun refreshAccount() {
        viewModelScope.launch {
            engine.refreshAccountAndSpecs().onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Unable to verify Colab subscription")
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            engine.disconnectRuntime()
            engine.authRepository.signOut()
            _showAuthScreen.value = true
        }
    }

    // --- Runtime Actions ---

    fun provisionRuntime(
        accelerator: String,
        variant: String,
        shape: String = "SHAPE_STANDARD",
        replaceExisting: Boolean = false
    ) {
        _showHardwareSheet.value = false
        runCatching { ColabMcpForegroundService.startVmKeepAlive(app) }
        viewModelScope.launch {
            engine.provisionRuntime(accelerator, variant, ActorSource.USER_GUI, shape, replaceExisting).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Runtime provisioning failed")
            }
        }
    }

    fun attachToRemoteRuntime(runtime: ActiveRuntime) {
        _showHardwareSheet.value = false
        runCatching { ColabMcpForegroundService.startVmKeepAlive(app) }
        viewModelScope.launch {
            engine.attachToRuntime(runtime, ActorSource.USER_GUI).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Unable to reattach to runtime")
            }
        }
    }

    fun terminateRemoteRuntime(runtimeId: String) {
        viewModelScope.launch {
            engine.terminateRemoteRuntime(runtimeId, ActorSource.USER_GUI).fold(
                onSuccess = { _uiMessages.tryEmit("Terminated existing Colab runtime") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Failed to terminate runtime") }
            )
        }
    }

    fun refreshRemoteRuntimes() {
        viewModelScope.launch {
            engine.refreshRemoteRuntimes().onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Unable to check active Colab runtimes")
            }
        }
    }

    fun disconnectRuntime() {
        _showHardwareSheet.value = false
        viewModelScope.launch {
            engine.disconnectRuntime(ActorSource.USER_GUI).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Disconnect failed")
            }
        }
    }

    fun dismissRuntimeError() {
        engine.clearRuntimeError()
    }

    // --- Notebook Actions ---

    fun createNewNotebook(name: String) {
        viewModelScope.launch {
            engine.newNotebook(name, ActorSource.USER_GUI)
        }
    }

    fun saveNotebook(path: String? = null) {
        viewModelScope.launch {
            engine.saveNotebook(path, ActorSource.USER_GUI).fold(
                onSuccess = { saved -> _uiMessages.tryEmit("Saved $saved") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Save failed") }
            )
        }
    }

    fun addCell(type: CellType, index: Int? = null) {
        viewModelScope.launch {
            engine.createCell(index = index, type = type, source = "", actor = ActorSource.USER_GUI)
        }
    }

    fun updateCellSource(cellId: String, source: String) {
        viewModelScope.launch {
            engine.updateCell(cellId, source, ActorSource.USER_GUI)
        }
    }

    fun deleteCell(cellId: String) {
        viewModelScope.launch {
            engine.deleteCell(cellId, ActorSource.USER_GUI)
        }
    }

    fun moveCell(cellId: String, newIndex: Int) {
        viewModelScope.launch {
            engine.moveCell(cellId, newIndex, ActorSource.USER_GUI)
        }
    }

    fun clearCellOutputs(cellId: String? = null) {
        viewModelScope.launch {
            engine.clearOutputs(cellId, ActorSource.USER_GUI)
        }
    }

    fun runCell(cellId: String) {
        if (engine.runtimeState.value is com.jua.colab.domain.model.RuntimeSessionState.Connected) {
            runCatching { ColabMcpForegroundService.startVmKeepAlive(app) }
        }
        viewModelScope.launch {
            engine.runCell(cellId, actor = ActorSource.USER_GUI).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Execution failed")
            }
        }
    }

    fun runAllCells() {
        if (engine.runtimeState.value is com.jua.colab.domain.model.RuntimeSessionState.Connected) {
            runCatching { ColabMcpForegroundService.startVmKeepAlive(app) }
        }
        viewModelScope.launch {
            engine.runAllCells(ActorSource.USER_GUI).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Run All failed")
            }
        }
    }

    fun interruptKernel() {
        viewModelScope.launch {
            engine.interruptKernel(ActorSource.USER_GUI).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Interrupt failed")
            }
        }
    }

    fun restartKernel() {
        viewModelScope.launch {
            engine.restartKernel(ActorSource.USER_GUI).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Restart failed")
            }
        }
    }

    fun sendCellInput(cellId: String, input: String) {
        viewModelScope.launch {
            engine.sendCellInput(cellId, input)
        }
    }

    fun refreshCellOutput(cellId: String) {
        viewModelScope.launch {
            engine.refreshCellOutput(cellId, ActorSource.USER_GUI).fold(
                onSuccess = { msg -> _uiMessages.tryEmit(msg) },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Unable to refresh output") }
            )
        }
    }

    fun mountGoogleDrive() {
        if (engine.runtimeState.value is com.jua.colab.domain.model.RuntimeSessionState.Connected) {
            runCatching { ColabMcpForegroundService.startVmKeepAlive(app) }
        }
        viewModelScope.launch {
            engine.mountGoogleDrive(ActorSource.USER_GUI).fold(
                onSuccess = { msg ->
                    _activeTab.value = WorkspaceTab.NOTEBOOK
                    _uiMessages.tryEmit(msg)
                },
                onFailure = { err ->
                    _uiMessages.tryEmit(err.message ?: "Drive mount failed")
                }
            )
        }
    }

    // --- Files & Terminal ---

    fun listFiles(path: String = currentDirectory.value) {
        viewModelScope.launch {
            engine.listFiles(path, ActorSource.USER_GUI).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Unable to list VM files")
            }
        }
    }

    fun openRemoteFile(path: String, type: String) {
        viewModelScope.launch {
            if (type == "directory") {
                listFiles(path)
            } else if (path.endsWith(".ipynb", ignoreCase = true) || type == "notebook") {
                engine.openNotebook(path, ActorSource.USER_GUI).fold(
                    onSuccess = {
                        _activeTab.value = WorkspaceTab.NOTEBOOK
                        _uiMessages.tryEmit("Opened ${path.substringAfterLast("/")}")
                    },
                    onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Open notebook failed") }
                )
            } else {
                engine.readFile(path).fold(
                    onSuccess = { (content, _) -> _previewFileContent.value = path to content },
                    onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Read file failed") }
                )
            }
        }
    }

    fun deleteRemoteFile(path: String) {
        viewModelScope.launch {
            engine.deleteFile(path, ActorSource.USER_GUI).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Delete failed")
            }
        }
    }

    fun uploadUriToVm(uri: Uri, displayName: String) {
        viewModelScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                app.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
            if (bytes == null) {
                _uiMessages.tryEmit("Unable to read selected file")
                return@launch
            }
            val dir = currentDirectory.value.trim('/')
            val targetPath = if (dir.isEmpty()) displayName else "$dir/$displayName"
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            engine.writeFile(targetPath, b64, isBase64 = true, actor = ActorSource.USER_GUI).fold(
                onSuccess = { _uiMessages.tryEmit("Uploaded $displayName") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Upload failed") }
            )
        }
    }

    fun downloadRemoteFile(item: RemoteFileItem) {
        if (item.type == "directory") {
            _uiMessages.tryEmit("Folders cannot be downloaded directly yet")
            return
        }
        if (engine.runtimeState.value !is RuntimeSessionState.Connected) {
            _uiMessages.tryEmit("Connect to a Colab VM first")
            return
        }
        viewModelScope.launch {
            app.fileDownloadManager.enqueueDownload(
                remotePath = item.path,
                fileName = item.name,
                expectedSizeBytes = item.sizeBytes
            )
            _uiMessages.tryEmit("Downloading ${item.name} in background")
        }
    }

    fun cancelDownload(id: String) {
        app.fileDownloadManager.cancelDownload(id)
    }

    fun retryDownload(id: String) {
        if (engine.runtimeState.value !is RuntimeSessionState.Connected) {
            _uiMessages.tryEmit("Connect to a Colab VM to resume download")
            return
        }
        app.fileDownloadManager.retryDownload(id)
    }

    fun removeDownload(id: String) {
        app.fileDownloadManager.removeDownload(id)
    }

    fun clearFinishedDownloads() {
        app.fileDownloadManager.clearFinished()
    }

    fun ensureTerminalConnected(rows: Int = 34, cols: Int = 64) {
        viewModelScope.launch {
            engine.connectInteractiveTerminal(rows, cols)
        }
    }

    fun sendTerminalInput(rawInput: String) {
        engine.sendTerminalInput(rawInput)
    }

    fun clearTerminalScreen() {
        engine.clearTerminalScreen()
    }

    fun restartTerminalPty(rows: Int = 34, cols: Int = 64) {
        viewModelScope.launch {
            engine.restartInteractiveTerminal(rows, cols)
        }
    }

    fun resizeTerminalPty(rows: Int, cols: Int) {
        engine.resizeTerminalPty(rows, cols)
    }

    fun runTerminalCommand(command: String) {
        viewModelScope.launch {
            engine.runShellCommand(command, ActorSource.USER_GUI)
        }
    }

    // --- MCP Bridge & Settings ---

    fun startMcpService() {
        ColabMcpForegroundService.startService(app)
    }

    fun stopMcpService() {
        ColabMcpForegroundService.stopService(app)
    }

    fun restartTunnel() {
        val intent = Intent(app, ColabMcpForegroundService::class.java).apply {
            action = ColabMcpForegroundService.ACTION_RESTART_TUNNEL
        }
        app.startService(intent)
    }

    fun regenerateBearerToken() {
        viewModelScope.launch {
            prefsRepo.regenerateBearerToken()
            _uiMessages.tryEmit("Bearer token rotated. Restart MCP Bridge if active.")
        }
    }

    fun setMcpRequireAuth(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setMcpRequireAuth(enabled) }
    }

    fun setMcpTunnelEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setMcpTunnelEnabled(enabled)
            val isServerRunning = engine.mcpServerState.value is McpServerState.Running
            if (isServerRunning) {
                val intent = Intent(app, ColabMcpForegroundService::class.java).apply {
                    action = if (enabled) {
                        ColabMcpForegroundService.ACTION_ENABLE_TUNNEL
                    } else {
                        ColabMcpForegroundService.ACTION_DISABLE_TUNNEL
                    }
                }
                app.startService(intent)
            } else if (!enabled) {
                app.tunnelManager.stop()
            }
            _uiMessages.tryEmit(
                if (enabled) "Cloudflare tunnel enabled"
                else "Cloudflare tunnel off (localhost MCP mode)"
            )
        }
    }

    fun setFollowAgent(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setFollowAgent(enabled) }
    }

    fun setConfirmExecution(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setConfirmCodeExecution(enabled) }
    }

    fun setDarkTheme(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setDarkTheme(enabled) }
    }

    fun clearAuditLogs() {
        viewModelScope.launch { engine.clearAuditLogs() }
    }

    fun resolveExecutionApproval(id: String, approved: Boolean) {
        engine.resolveExecutionApproval(id, approved)
    }

    override fun onCleared() {
        cancelActiveAuth()
        super.onCleared()
    }
}
