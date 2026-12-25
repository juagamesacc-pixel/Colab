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
import com.jua.colab.domain.model.ColabSessionSummary
import com.jua.colab.domain.model.DownloadTask
import com.jua.colab.domain.model.McpServerState
import com.jua.colab.domain.model.FileKind
import com.jua.colab.domain.model.RemoteFileItem
import com.jua.colab.domain.model.RemoteFilePreview
import com.jua.colab.domain.model.fileKindFor
import com.jua.colab.domain.model.isNotebookPath
import com.jua.colab.domain.model.RuntimeSpec
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.engine.ColabWorkspaceEngine
import com.jua.colab.service.ColabMcpForegroundService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class WorkspaceTab(val label: String) {
    NOTEBOOK("Notebook"),
    FILES("Files"),
    TERMINAL("Terminal"),
    MCP_BRIDGE("MCP Bridge")
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ColabMcpApplication
    private val sessionManager = app.sessionManager
    val engine: ColabWorkspaceEngine
        get() = sessionManager.activeEngine
    private val prefsRepo = app.preferencesRepository

    val preferences: StateFlow<AppPreferences> = prefsRepo.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppPreferences())

    val sessions: StateFlow<List<ColabSessionSummary>> = sessionManager.sessions

    val notebook = sessionManager.activeSession
        .flatMapLatest { it.engine.notebook }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.notebook.value)
    val runtimeState = sessionManager.activeSession
        .flatMapLatest { it.engine.runtimeState }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.runtimeState.value)
    val runtimeSpecs = sessionManager.activeSession
        .flatMapLatest { it.engine.runtimeSpecs }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.runtimeSpecs.value)
    val remoteRuntimes = sessionManager.activeSession
        .flatMapLatest { it.engine.remoteRuntimes }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.remoteRuntimes.value)
    val accountStatus = sessionManager.activeSession
        .flatMapLatest { it.engine.accountStatus }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.accountStatus.value)
    val knownGmails = app.authRepository.knownGmails
    val desktopOAuthConfig = app.authRepository.desktopOAuthConfig
    val files = sessionManager.activeSession
        .flatMapLatest { it.engine.files }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.files.value)
    val currentDirectory = sessionManager.activeSession
        .flatMapLatest { it.engine.currentDirectory }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.currentDirectory.value)
    val terminalEntries = sessionManager.activeSession
        .flatMapLatest { it.engine.terminalEntries }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.terminalEntries.value)
    val terminalLines = sessionManager.activeSession
        .flatMapLatest { it.engine.terminalLines }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.terminalLines.value)
    val terminalConnectionStatus = sessionManager.activeSession
        .flatMapLatest { it.engine.terminalConnectionStatus }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.terminalConnectionStatus.value)
    val isKernelReconnecting = sessionManager.activeSession
        .flatMapLatest { it.engine.isKernelReconnecting }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.isKernelReconnecting.value)
    val mcpServerState = sessionManager.activeSession
        .flatMapLatest { it.engine.mcpServerState }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.mcpServerState.value)
    val tunnelState = sessionManager.activeSession
        .flatMapLatest { it.engine.tunnelState }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.tunnelState.value)
    val auditLogs = sessionManager.activeSession
        .flatMapLatest { it.engine.auditLogs }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.auditLogs.value)
    val workspaceEvents = sessionManager.activeSession
        .flatMapLatest { it.engine.workspaceEvents }
    val pendingApproval = sessionManager.activeSession
        .flatMapLatest { it.engine.pendingApproval }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.pendingApproval.value)
    val refreshingCellIds = sessionManager.activeSession
        .flatMapLatest { it.engine.refreshingCellIds }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeEngine.refreshingCellIds.value)
    val downloads: StateFlow<List<DownloadTask>> = sessionManager.activeSession
        .flatMapLatest { it.downloadManager.downloads }
        .stateIn(viewModelScope, SharingStarted.Eagerly, sessionManager.activeDownloadManager.downloads.value)

    val appPackageName: String = application.packageName
    val appSigningSha1: String = app.authRepository.getAppSigningSha1()

    private var loopbackAuthJob: Job? = null

    private val _selectedGmail = MutableStateFlow(
        app.authRepository.accountStatus.value.email
            ?: app.authRepository.knownGmails.value.firstOrNull()
    )
    val selectedGmail: StateFlow<String?> = _selectedGmail.asStateFlow()

    private val _isAddingAccount = MutableStateFlow(false)
    val isAddingAccount: StateFlow<Boolean> = _isAddingAccount.asStateFlow()

    private val _isAuthenticating = MutableStateFlow(false)
    val isAuthenticating: StateFlow<Boolean> = _isAuthenticating.asStateFlow()

    private val _authSetupError = MutableStateFlow<String?>(null)
    val authSetupError: StateFlow<String?> = _authSetupError.asStateFlow()

    private val _lastSavedAccountEmail = MutableStateFlow<String?>(null)
    val lastSavedAccountEmail: StateFlow<String?> = _lastSavedAccountEmail.asStateFlow()

    private val _activeTab = MutableStateFlow(WorkspaceTab.NOTEBOOK)
    val activeTab: StateFlow<WorkspaceTab> = _activeTab.asStateFlow()

    private val _showAuthScreen = MutableStateFlow(!app.authRepository.accountStatus.value.isSignedIn)
    val showAuthScreen: StateFlow<Boolean> = _showAuthScreen.asStateFlow()

    private val _showAccountsSheet = MutableStateFlow(false)
    val showAccountsSheet: StateFlow<Boolean> = _showAccountsSheet.asStateFlow()

    private val _showHardwareSheet = MutableStateFlow(false)
    val showHardwareSheet: StateFlow<Boolean> = _showHardwareSheet.asStateFlow()

    private val _showDownloadManager = MutableStateFlow(false)
    val showDownloadManager: StateFlow<Boolean> = _showDownloadManager.asStateFlow()

    private val _previewFileContent = MutableStateFlow<RemoteFilePreview?>(null)
    val previewFileContent: StateFlow<RemoteFilePreview?> = _previewFileContent.asStateFlow()

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val uiMessages = _uiMessages.asSharedFlow()

    fun selectTab(tab: WorkspaceTab) {
        _activeTab.value = tab
        if (tab == WorkspaceTab.TERMINAL && engine.runtimeState.value is com.jua.colab.domain.model.RuntimeSessionState.Connected) {
            ensureTerminalConnected()
        }
    }

    fun openAuthScreen() {
        _isAddingAccount.value = false
        _lastSavedAccountEmail.value = null
        _authSetupError.value = null
        app.authRepository.refreshKnownGmails()
        _showAuthScreen.value = true
    }

    fun openAddAccountScreen() {
        _isAddingAccount.value = true
        _selectedGmail.value = null
        _lastSavedAccountEmail.value = null
        _authSetupError.value = null
        app.authRepository.refreshKnownGmails()
        _showAuthScreen.value = true
    }

    fun clearAuthStepError() {
        _authSetupError.value = null
    }

    fun setShowAccountsSheet(show: Boolean) {
        _showAccountsSheet.value = show
    }

    fun switchSession(sessionId: String, closeAuthScreen: Boolean = true) {
        val target = sessionManager.switchToSession(sessionId) ?: return
        val status = app.authRepository.getAccountStatus(target.accountId)
        val email = status.email
        _selectedGmail.value = email
        _previewFileContent.value = null
        _isAddingAccount.value = false
        if (closeAuthScreen) {
            _lastSavedAccountEmail.value = null
            _showAuthScreen.value = false
        }
        val label = email ?: "account"
        val targetEngine = target.engine
        val currentRuntimeState = targetEngine.runtimeState.value

        when {
            currentRuntimeState is RuntimeSessionState.Connected -> {
                _uiMessages.tryEmit("Switched to $label (${currentRuntimeState.runtime.label})")
                viewModelScope.launch {
                    targetEngine.listFiles(targetEngine.currentDirectory.value, ActorSource.USER_GUI)
                }
            }
            currentRuntimeState is RuntimeSessionState.Provisioning -> {
                _uiMessages.tryEmit("Switched to $label (connecting...)")
            }
            status.isSignedIn && !status.needsReauth -> {
                _uiMessages.tryEmit("Switched to $label — checking existing VMs...")
                viewModelScope.launch {
                    targetEngine.connectToExistingRuntimeIfAny(ActorSource.USER_GUI).fold(
                        onSuccess = { attached ->
                            if (attached) {
                                _uiMessages.tryEmit("Connected to existing VM on $label")
                            } else {
                                _uiMessages.tryEmit("No active VM on $label. Tap Connect VM to create one.")
                            }
                        },
                        onFailure = { err ->
                            _uiMessages.tryEmit(err.message ?: "Unable to check VMs on $label")
                        }
                    )
                }
            }
            else -> {
                _uiMessages.tryEmit("Switched to $label")
            }
        }
    }

    fun removeAccount(accountId: String, disconnectRemote: Boolean) {
        viewModelScope.launch {
            sessionManager.removeAccountAndSession(accountId, disconnectRemote = disconnectRemote)
            val remaining = app.authRepository.accounts.value
            if (remaining.isEmpty()) {
                _selectedGmail.value = null
                _showAuthScreen.value = true
                _uiMessages.tryEmit("Account removed")
            } else {
                _selectedGmail.value = app.authRepository.accountStatus.value.email
                _uiMessages.tryEmit("Account removed. Switched to ${_selectedGmail.value ?: "next account"}")
            }
        }
    }

    fun enterWorkspace() {
        _isAddingAccount.value = false
        _lastSavedAccountEmail.value = null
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
        val addingNew = _isAddingAccount.value
        val status = accountStatus.value
        if (!addingNew && status.isSignedIn && status.hasRefreshToken && !status.needsReauth) {
            viewModelScope.launch {
                _isAuthenticating.value = true
                val refreshed = app.authRepository.getValidAccessToken(forceRefresh = true)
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
            when (val outcome = app.authRepository.authorizeWithPlayServices(activity, email, preferNewAccount = addingNew)) {
                is PlayServicesAuthOutcome.Authorized -> {
                    app.authRepository.enrichProfileIfAuthorized(outcome.email ?: email)
                    val resolvedEmail = outcome.email ?: email ?: "Google Account"
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _isAddingAccount.value = false
                    _lastSavedAccountEmail.value = resolvedEmail
                    _selectedGmail.value = outcome.email ?: email
                    _uiMessages.tryEmit("Signed in & saved $resolvedEmail")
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
            val addingNew = _isAddingAccount.value
            app.authRepository.authorizeWithDesktopLoopback(
                clientId = cleanClientId,
                clientSecret = clientSecret,
                loginHint = _selectedGmail.value,
                preferNewAccount = addingNew,
                onLaunchAuthUrl = onLaunchBrowserUrl
            ).fold(
                onSuccess = { email ->
                    val resolvedEmail = email ?: _selectedGmail.value ?: "Google Account"
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _isAddingAccount.value = false
                    _lastSavedAccountEmail.value = resolvedEmail
                    if (!email.isNullOrBlank()) _selectedGmail.value = email
                    _uiMessages.tryEmit("Persistent login saved for $resolvedEmail")
                    engine.refreshAccountAndSpecs()
                },
                onFailure = { err ->
                    _isAuthenticating.value = false
                    val msg = err.message ?: "Desktop OAuth sign-in failed"
                    _authSetupError.value = msg
                    _uiMessages.tryEmit(msg)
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
            val addingNew = _isAddingAccount.value
            app.authRepository.importPersistentRefreshCredentials(
                refreshToken = refreshToken,
                clientId = clientId,
                clientSecret = clientSecret,
                emailHint = chosenEmail,
                preferNewAccount = addingNew
            ).fold(
                onSuccess = { resolvedEmail ->
                    val displayEmail = resolvedEmail ?: chosenEmail ?: "Google Account"
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _isAddingAccount.value = false
                    _lastSavedAccountEmail.value = displayEmail
                    if (!resolvedEmail.isNullOrBlank()) _selectedGmail.value = resolvedEmail
                    _uiMessages.tryEmit("Persistent OAuth credentials verified & saved")
                    onComplete()
                    engine.refreshAccountAndSpecs()
                },
                onFailure = { err ->
                    _isAuthenticating.value = false
                    val msg = err.message ?: "Failed to verify refresh token"
                    _authSetupError.value = msg
                    _uiMessages.tryEmit(msg)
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
            val addingNew = _isAddingAccount.value
            app.authRepository.handleAuthorizationClientResult(data, _selectedGmail.value, preferNewAccount = addingNew).fold(
                onSuccess = { email ->
                    val resolvedEmail = email ?: _selectedGmail.value ?: "Google Account"
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _isAddingAccount.value = false
                    _lastSavedAccountEmail.value = resolvedEmail
                    if (!email.isNullOrBlank()) _selectedGmail.value = email
                    _uiMessages.tryEmit("Signed in & saved $resolvedEmail")
                    engine.refreshAccountAndSpecs()
                },
                onFailure = { err ->
                    _isAuthenticating.value = false
                    if (app.authRepository.isUnregisteredOnApiConsole(err)) {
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
        return app.authRepository.buildAuthorizationIntent(clientId, _selectedGmail.value)
    }

    fun handleOAuthResult(data: Intent?) {
        viewModelScope.launch {
            _isAuthenticating.value = true
            val addingNew = _isAddingAccount.value
            app.authRepository.handleAuthorizationResult(data, _selectedGmail.value, preferNewAccount = addingNew).fold(
                onSuccess = { email ->
                    app.authRepository.enrichProfileIfAuthorized(email ?: _selectedGmail.value)
                    val resolvedEmail = email ?: _selectedGmail.value ?: "Google Account"
                    _isAuthenticating.value = false
                    _authSetupError.value = null
                    _isAddingAccount.value = false
                    _lastSavedAccountEmail.value = resolvedEmail
                    if (!email.isNullOrBlank()) _selectedGmail.value = email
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
        val addingNew = _isAddingAccount.value
        val targetAccountId = app.authRepository.setManualAccessToken(token, chosenEmail, preferNewAccount = addingNew)
        _authSetupError.value = null
        _isAddingAccount.value = false
        _lastSavedAccountEmail.value = chosenEmail ?: "Google Account"
        if (!chosenEmail.isNullOrBlank()) _selectedGmail.value = chosenEmail
        viewModelScope.launch {
            app.authRepository.syncManualTokenExpiry(targetAccountId)
            engine.refreshAccountAndSpecs()
        }
        _uiMessages.tryEmit("Access token saved")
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
            sessionManager.signOutActiveSession(disconnectRemote = true)
            val remaining = app.authRepository.accounts.value
            if (remaining.isEmpty()) {
                _selectedGmail.value = null
                _showAuthScreen.value = true
            } else {
                _selectedGmail.value = app.authRepository.accountStatus.value.email
                _showAuthScreen.value = false
                _uiMessages.tryEmit("Signed out. Switched to ${_selectedGmail.value ?: "next account"}")
            }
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

    /**
     * Central file-open routing:
     *  - folders navigate in place,
     *  - ONLY `.ipynb` files open in the Notebook tab,
     *  - everything else loads into the built-in viewers (CSV / code / image /
     *    text), with oversized or binary files shown as a download card.
     */
    fun openRemoteFile(item: RemoteFileItem) {
        val path = item.path
        viewModelScope.launch {
            when {
                item.type == "directory" -> listFiles(path)

                isNotebookPath(path) -> {
                    engine.openNotebook(path, ActorSource.USER_GUI).fold(
                        onSuccess = {
                            _activeTab.value = WorkspaceTab.NOTEBOOK
                            _uiMessages.tryEmit("Opened ${path.substringAfterLast("/")}")
                        },
                        onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Open notebook failed") }
                    )
                }

                // NOTE: no `item.type == "notebook"` guard here — Colab's
                // contents API also tags Markdown files as type "notebook",
                // which used to block .md files from ever reaching the
                // markdown viewer below. Extension (.ipynb) decides routing.

                else -> {
                    val kind = fileKindFor(path)
                    val size = item.sizeBytes
                    val tooLarge = size != null && size > previewByteLimit(kind)
                    if (kind == FileKind.BINARY || kind == FileKind.DATA || tooLarge) {
                        _previewFileContent.value = RemoteFilePreview(
                            path = path,
                            content = "",
                            format = "binary",
                            sizeBytes = size
                        )
                    } else {
                        engine.readFile(path).fold(
                            onSuccess = { (content, format) ->
                                _previewFileContent.value = RemoteFilePreview(
                                    path = path,
                                    content = content,
                                    format = format,
                                    sizeBytes = size
                                )
                            },
                            onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Read file failed") }
                        )
                    }
                }
            }
        }
    }

    private fun previewByteLimit(kind: FileKind): Long = when (kind) {
        FileKind.IMAGE -> 10L * 1024 * 1024
        FileKind.BINARY, FileKind.DATA -> 0L
        else -> 2L * 1024 * 1024
    }

    fun deleteRemoteFile(path: String) {
        viewModelScope.launch {
            engine.deleteFile(path, ActorSource.USER_GUI).onFailure { err ->
                _uiMessages.tryEmit(err.message ?: "Delete failed")
            }
        }
    }

    fun deleteRemoteFiles(paths: List<String>) {
        viewModelScope.launch {
            var deleted = 0
            for (path in paths) {
                if (engine.deleteFile(path, ActorSource.USER_GUI).isSuccess) deleted++
            }
            _uiMessages.tryEmit(
                if (paths.size == 1) {
                    "Deleted ${paths.first().substringAfterLast("/")}"
                } else {
                    "Deleted $deleted of ${paths.size} items"
                }
            )
        }
    }

    /** Save edits from the built-in code / CSV viewers back to the VM. */
    fun saveRemoteFile(path: String, content: String) {
        viewModelScope.launch {
            engine.writeFile(path, content, actor = ActorSource.USER_GUI).fold(
                onSuccess = { _uiMessages.tryEmit("Saved ${path.substringAfterLast("/")}") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Save failed") }
            )
        }
    }

    fun createRemoteDirectory(path: String) {
        viewModelScope.launch {
            engine.createDirectory(path, ActorSource.USER_GUI).fold(
                onSuccess = { _uiMessages.tryEmit("Created folder ${path.substringAfterLast("/").ifBlank { path }}") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Could not create folder") }
            )
        }
    }

    fun createRemoteFile(path: String, content: String) {
        viewModelScope.launch {
            engine.writeFile(path, content, actor = ActorSource.USER_GUI).fold(
                onSuccess = { _uiMessages.tryEmit("Created ${path.substringAfterLast("/").ifBlank { path }}") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Could not create file") }
            )
        }
    }

    fun createRemoteNotebook(path: String) {
        viewModelScope.launch {
            engine.createNotebookFile(path, ActorSource.USER_GUI).fold(
                onSuccess = { _uiMessages.tryEmit("Created ${path.substringAfterLast("/").ifBlank { path }}") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Could not create notebook") }
            )
        }
    }

    fun renameRemoteFile(oldPath: String, newPath: String) {
        viewModelScope.launch {
            engine.renameFile(oldPath, newPath, ActorSource.USER_GUI).fold(
                onSuccess = { _uiMessages.tryEmit("Renamed to ${newPath.substringAfterLast("/").ifBlank { newPath }}") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Rename failed") }
            )
        }
    }

    fun copyRemoteFileTo(srcPath: String, destDir: String) {
        viewModelScope.launch {
            engine.copyFileTo(srcPath, destDir, ActorSource.USER_GUI).fold(
                onSuccess = { _uiMessages.tryEmit("Copied to ${destDir.ifBlank { "/content" }}") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Copy failed") }
            )
        }
    }

    fun moveRemoteFileTo(srcPath: String, destDir: String) {
        viewModelScope.launch {
            engine.moveFileTo(srcPath, destDir, ActorSource.USER_GUI).fold(
                onSuccess = { _uiMessages.tryEmit("Moved to ${destDir.ifBlank { "/content" }}") },
                onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Move failed") }
            )
        }
    }

    fun zipRemoteItem(item: RemoteFileItem, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                engine.zipItem(item.path, ActorSource.USER_GUI).fold(
                    onSuccess = { dest -> _uiMessages.tryEmit("Created ${dest.substringAfterLast("/")}") },
                    onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Could not zip ${item.name}") }
                )
            } finally {
                onDone()
            }
        }
    }

    fun unzipRemoteItem(item: RemoteFileItem, destDir: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                engine.unzipItem(item.path, destDir, ActorSource.USER_GUI).fold(
                    onSuccess = { dest ->
                        _uiMessages.tryEmit("Extracted ${item.name} to ${if (dest.isBlank()) "/content" else "/content/$dest"}")
                    },
                    onFailure = { err -> _uiMessages.tryEmit(err.message ?: "Could not extract ${item.name}") }
                )
            } finally {
                onDone()
            }
        }
    }

    /** Recursive folder size for the Properties dialog (contents API has no directory size). */
    fun fetchFolderSize(path: String, onResult: (Long?) -> Unit) {
        viewModelScope.launch {
            onResult(engine.folderSizeBytes(path).getOrNull())
        }
    }

    /** Lists a folder for the destination picker without disturbing Files-tab state. */
    fun fetchDirectory(
        path: String,
        onSuccess: (List<RemoteFileItem>) -> Unit,
        onError: (String?) -> Unit
    ) {
        viewModelScope.launch {
            engine.listDirectory(path).fold(
                onSuccess = onSuccess,
                onFailure = { err -> onError(err.message) }
            )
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

    fun pauseDownload(id: String) {
        app.fileDownloadManager.pauseDownload(id)
    }

    fun resumeDownload(id: String) {
        if (engine.runtimeState.value !is RuntimeSessionState.Connected) {
            _uiMessages.tryEmit("Connect to a Colab VM to resume download")
            return
        }
        app.fileDownloadManager.resumeDownload(id)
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
