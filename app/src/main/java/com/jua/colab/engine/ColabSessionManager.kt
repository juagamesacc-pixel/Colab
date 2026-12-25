package com.jua.colab.engine

import android.content.Context
import com.jua.colab.data.auth.AuthRepository
import com.jua.colab.data.colab.ColabControlApi
import com.jua.colab.data.download.FileDownloadManager
import com.jua.colab.data.jupyter.JupyterSessionClient
import com.jua.colab.data.local.ColabMcpDatabase
import com.jua.colab.data.local.PreferencesRepository
import com.jua.colab.domain.model.AccountStatus
import com.jua.colab.domain.model.ColabSessionSummary
import com.jua.colab.domain.model.McpServerState
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.domain.model.TunnelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ColabSession(
    val sessionId: String,
    val accountId: String,
    val colabControlApi: ColabControlApi,
    val jupyterClient: JupyterSessionClient,
    val engine: ColabWorkspaceEngine,
    val downloadManager: FileDownloadManager
)

/**
 * Manages multiple independent Google Colab sessions across multiple authenticated accounts.
 * Each session owns its own ColabControlApi, JupyterSessionClient, WebSocket/PTY, notebook state,
 * and FileDownloadManager so sessions can run concurrently without interfering with each other.
 */
class ColabSessionManager(
    private val context: Context,
    private val database: ColabMcpDatabase,
    private val preferencesRepository: PreferencesRepository,
    val authRepository: AuthRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionsLock = Any()
    private val sessionsMap = LinkedHashMap<String, ColabSession>()
    private val runtimeObservers = LinkedHashMap<String, Job>()
    private var didAssignDownloadRestore = false

    private var lastMcpServerState: McpServerState = McpServerState.Stopped
    private var lastTunnelState: TunnelState = TunnelState.Stopped

    private val _activeSession: MutableStateFlow<ColabSession>
    val activeSession: StateFlow<ColabSession>

    /**
     * True once [_activeSession] has been assigned in init. Session creation
     * (inside init) immediately launches a `runtimeState.collect` observer that
     * calls [publishSummaries], which reads [_activeSession] — before this flag
     * is set that backing field is still null, so publishSummaries must no-op.
     */
    @Volatile
    private var isReady = false

    private val _sessions = MutableStateFlow<List<ColabSessionSummary>>(emptyList())
    val sessions: StateFlow<List<ColabSessionSummary>> = _sessions.asStateFlow()

    private val _hasAnyActiveVm = MutableStateFlow(false)
    val hasAnyActiveVm: StateFlow<Boolean> = _hasAnyActiveVm.asStateFlow()

    init {
        val initialAccounts = authRepository.accounts.value
        val initialActiveAccountId = authRepository.activeAccountId.value
        val initialSession: ColabSession

        synchronized(sessionsLock) {
            if (initialAccounts.isNotEmpty()) {
                for (acct in initialAccounts) {
                    getOrCreateSessionLocked(acct.accountId)
                }
                val activeId = initialActiveAccountId?.takeIf { sessionsMap.containsKey(it) }
                    ?: initialAccounts.first().accountId
                initialSession = sessionsMap.getValue(activeId)
            } else {
                initialSession = getOrCreateSessionLocked(DEFAULT_PLACEHOLDER_SESSION_ID)
            }
        }

        _activeSession = MutableStateFlow(initialSession)
        activeSession = _activeSession.asStateFlow()
        isReady = true
        publishSummaries()

        // Keep sessions map in sync with AuthRepository accounts
        scope.launch {
            authRepository.accounts.collect { accountList ->
                var newActive: ColabSession? = null
                synchronized(sessionsLock) {
                    if (accountList.isNotEmpty()) {
                        for (acct in accountList) {
                            getOrCreateSessionLocked(acct.accountId)
                        }
                        val activeAcctId = authRepository.activeAccountId.value
                        val currentActive = _activeSession.value
                        // If placeholder session was active and a real account was just added, migrate seamlessly
                        if (currentActive.sessionId == DEFAULT_PLACEHOLDER_SESSION_ID) {
                            val targetId = activeAcctId?.takeIf { sessionsMap.containsKey(it) }
                                ?: accountList.first().accountId
                            newActive = sessionsMap[targetId]
                            removeSessionLocked(DEFAULT_PLACEHOLDER_SESSION_ID)
                        } else if (activeAcctId != null && activeAcctId != currentActive.accountId) {
                            sessionsMap[activeAcctId]?.let { newActive = it }
                        }
                    } else {
                        if (!sessionsMap.containsKey(DEFAULT_PLACEHOLDER_SESSION_ID)) {
                            newActive = getOrCreateSessionLocked(DEFAULT_PLACEHOLDER_SESSION_ID)
                        }
                    }
                }
                newActive?.let { _activeSession.value = it }
                publishSummaries()
            }
        }

        scope.launch {
            authRepository.activeAccountId.collect { activeAcctId ->
                if (activeAcctId.isNullOrBlank()) return@collect
                val target = synchronized(sessionsLock) {
                    if (sessionsMap.containsKey(activeAcctId)) {
                        sessionsMap.getValue(activeAcctId)
                    } else if (authRepository.accounts.value.any { it.accountId == activeAcctId }) {
                        getOrCreateSessionLocked(activeAcctId)
                    } else {
                        null
                    }
                }
                if (target != null && _activeSession.value.sessionId != target.sessionId) {
                    _activeSession.value = target
                }
                publishSummaries()
            }
        }
    }

    val activeEngine: ColabWorkspaceEngine
        get() = _activeSession.value.engine

    val activeDownloadManager: FileDownloadManager
        get() = _activeSession.value.downloadManager

    fun allSessions(): List<ColabSession> = synchronized(sessionsLock) { sessionsMap.values.toList() }

    fun getSession(sessionIdOrAccountOrEmail: String): ColabSession? {
        val needle = sessionIdOrAccountOrEmail.trim().lowercase()
        if (needle.isEmpty()) return null
        return synchronized(sessionsLock) {
            sessionsMap[sessionIdOrAccountOrEmail]
                ?: sessionsMap.values.firstOrNull { it.accountId.equals(sessionIdOrAccountOrEmail, ignoreCase = true) }
                ?: sessionsMap.values.firstOrNull { session ->
                    val email = authRepository.getAccountStatus(session.accountId).email
                    email?.trim()?.lowercase() == needle
                }
        }
    }

    fun resolveEngine(sessionIdOrEmail: String?): ColabWorkspaceEngine {
        if (!sessionIdOrEmail.isNullOrBlank()) {
            getSession(sessionIdOrEmail)?.let { return it.engine }
        }
        return _activeSession.value.engine
    }

    fun switchToSession(sessionId: String): ColabSession? {
        val target = getSession(sessionId) ?: return null
        if (_activeSession.value.sessionId != target.sessionId) {
            _activeSession.value = target
        }
        if (target.accountId != DEFAULT_PLACEHOLDER_SESSION_ID) {
            authRepository.setActiveAccount(target.accountId)
        }
        publishSummaries()
        return target
    }

    fun updateMcpServerState(state: McpServerState) {
        lastMcpServerState = state
        allSessions().forEach { it.engine.updateMcpServerState(state) }
    }

    fun updateTunnelState(state: TunnelState) {
        lastTunnelState = state
        allSessions().forEach { it.engine.updateTunnelState(state) }
    }

    fun onNetworkConnectivityRestored() {
        allSessions().forEach { it.engine.onNetworkConnectivityRestored() }
    }

    suspend fun removeAccountAndSession(accountId: String, disconnectRemote: Boolean = false) {
        val sessionToDispose = synchronized(sessionsLock) {
            val target = sessionsMap.remove(accountId)
            runtimeObservers.remove(accountId)?.cancel()
            target
        }

        sessionToDispose?.engine?.disposeSession(disconnectRemote = disconnectRemote)
        authRepository.removeAccount(accountId)

        val nextActive = synchronized(sessionsLock) {
            val remainingReal = authRepository.accounts.value
            val chosenId = authRepository.activeAccountId.value
                ?.takeIf { sessionsMap.containsKey(it) }
                ?: remainingReal.firstOrNull()?.accountId?.takeIf { sessionsMap.containsKey(it) }
            if (chosenId != null) {
                sessionsMap.getValue(chosenId)
            } else {
                getOrCreateSessionLocked(DEFAULT_PLACEHOLDER_SESSION_ID)
            }
        }
        _activeSession.value = nextActive
        publishSummaries()
    }

    suspend fun signOutActiveSession(disconnectRemote: Boolean = true) {
        val current = _activeSession.value
        if (current.accountId == DEFAULT_PLACEHOLDER_SESSION_ID) return
        removeAccountAndSession(current.accountId, disconnectRemote = disconnectRemote)
    }

    private fun getOrCreateSessionLocked(accountId: String): ColabSession {
        sessionsMap[accountId]?.let { return it }
        val api = ColabControlApi(
            authRepository = authRepository,
            preferencesRepository = preferencesRepository,
            accountId = if (accountId == DEFAULT_PLACEHOLDER_SESSION_ID) null else accountId
        )
        val jupyter = JupyterSessionClient()
        val engine = ColabWorkspaceEngine(
            database = database,
            preferencesRepository = preferencesRepository,
            authRepository = authRepository,
            colabControlApi = api,
            jupyterClient = jupyter,
            accountId = if (accountId == DEFAULT_PLACEHOLDER_SESSION_ID) null else accountId
        )
        engine.updateMcpServerState(lastMcpServerState)
        engine.updateTunnelState(lastTunnelState)
        val shouldRestoreDownloads = !didAssignDownloadRestore
        didAssignDownloadRestore = true
        val downloadManager = FileDownloadManager(
            context = context,
            downloadDao = database.fileDownloadDao(),
            jupyterClient = jupyter,
            colabControlApi = api,
            runtimeStateFlow = engine.runtimeState,
            restoreInterruptedOnStart = shouldRestoreDownloads
        )
        val session = ColabSession(
            sessionId = accountId,
            accountId = accountId,
            colabControlApi = api,
            jupyterClient = jupyter,
            engine = engine,
            downloadManager = downloadManager
        )
        sessionsMap[accountId] = session
        runtimeObservers[accountId] = scope.launch {
            engine.runtimeState.collect {
                publishSummaries()
            }
        }
        return session
    }

    private fun removeSessionLocked(sessionId: String) {
        runtimeObservers.remove(sessionId)?.cancel()
        val removed = sessionsMap.remove(sessionId)
        if (removed != null) {
            scope.launch {
                runCatching { removed.engine.disposeSession(disconnectRemote = false) }
            }
        }
    }

    private fun publishSummaries() {
        // Called by runtimeState observers launched during session creation in
        // init, possibly before _activeSession is assigned — skip until ready.
        // The explicit publishSummaries() right after assignment covers startup.
        if (!isReady) return
        val activeId = _activeSession.value.sessionId
        val accountMap: Map<String, AccountStatus> = authRepository.accounts.value.associateBy { it.accountId }
        val snapshot = synchronized(sessionsLock) {
            sessionsMap.values
                .filter { it.accountId != DEFAULT_PLACEHOLDER_SESSION_ID || accountMap.isEmpty() }
                .map { s ->
                    val acct = accountMap[s.accountId] ?: AccountStatus(accountId = s.accountId)
                    ColabSessionSummary(
                        sessionId = s.sessionId,
                        accountId = s.accountId,
                        email = acct.email,
                        displayName = acct.displayName,
                        subscriptionTier = acct.subscriptionTier,
                        authMode = acct.authMode,
                        hasRefreshToken = acct.hasRefreshToken,
                        needsReauth = acct.needsReauth,
                        runtimeState = s.engine.runtimeState.value,
                        isActive = s.sessionId == activeId
                    )
                }
        }
        _sessions.value = snapshot
        _hasAnyActiveVm.value = snapshot.any { it.runtimeState !is RuntimeSessionState.Disconnected }
    }

    companion object {
        const val DEFAULT_PLACEHOLDER_SESSION_ID = "default_session"
    }
}
