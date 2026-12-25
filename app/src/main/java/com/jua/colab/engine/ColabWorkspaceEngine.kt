package com.jua.colab.engine

import com.jua.colab.data.auth.AuthRepository
import com.jua.colab.data.colab.AuthExpiredException
import com.jua.colab.data.colab.ColabControlApi
import com.jua.colab.data.jupyter.IpynbSerializer
import com.jua.colab.data.jupyter.JupyterIopubEvent
import com.jua.colab.data.jupyter.JupyterSessionClient
import com.jua.colab.data.jupyter.TerminalConnectionStatus
import com.jua.colab.ui.terminal.PtyTerminalBuffer
import com.jua.colab.data.local.CachedNotebookEntity
import com.jua.colab.data.local.CellHistoryEntity
import com.jua.colab.data.local.ColabMcpDatabase
import com.jua.colab.data.local.McpAuditEntity
import com.jua.colab.data.local.PreferencesRepository
import com.jua.colab.domain.model.AccountStatus
import com.jua.colab.domain.model.ActiveRuntime
import com.jua.colab.domain.model.ActorSource
import com.jua.colab.domain.model.CellExecState
import com.jua.colab.domain.model.CellExecutionResult
import com.jua.colab.domain.model.CellOutput
import com.jua.colab.domain.model.CellType
import com.jua.colab.domain.model.McpAuditLog
import com.jua.colab.domain.model.McpServerState
import com.jua.colab.domain.model.NotebookCell
import com.jua.colab.domain.model.NotebookDocument
import com.jua.colab.domain.model.PendingExecutionApproval
import com.jua.colab.domain.model.RemoteFileItem
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.domain.model.RuntimeSpec
import com.jua.colab.domain.model.TerminalEntry
import com.jua.colab.domain.model.TunnelState
import com.jua.colab.domain.model.WorkspaceEvent
import com.jua.colab.domain.model.mergeJupyterStreamText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Single Source of Truth ("One Channel") shared by Jetpack Compose GUI and Embedded MCP Server.
 * Every mutation and execution flows through here so GUI and AI agents never desync.
 */
class ColabWorkspaceEngine(
    private val database: ColabMcpDatabase,
    private val preferencesRepository: PreferencesRepository,
    val authRepository: AuthRepository,
    private val colabControlApi: ColabControlApi,
    private val jupyterClient: JupyterSessionClient,
    val accountId: String? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val docMutex = Mutex()
    private val execMutex = Mutex()

    private val _notebook = MutableStateFlow(NotebookDocument())
    val notebook: StateFlow<NotebookDocument> = _notebook.asStateFlow()

    private val _runtimeState = MutableStateFlow<RuntimeSessionState>(RuntimeSessionState.Disconnected)
    val runtimeState: StateFlow<RuntimeSessionState> = _runtimeState.asStateFlow()

    private val _runtimeSpecs = MutableStateFlow<List<RuntimeSpec>>(defaultCatalogSpecs())
    val runtimeSpecs: StateFlow<List<RuntimeSpec>> = _runtimeSpecs.asStateFlow()

    private val _remoteRuntimes = MutableStateFlow<List<ActiveRuntime>>(emptyList())
    val remoteRuntimes: StateFlow<List<ActiveRuntime>> = _remoteRuntimes.asStateFlow()

    private val _files = MutableStateFlow<List<RemoteFileItem>>(emptyList())
    val files: StateFlow<List<RemoteFileItem>> = _files.asStateFlow()

    private val _currentDirectory = MutableStateFlow("")
    val currentDirectory: StateFlow<String> = _currentDirectory.asStateFlow()

    private val ptyBuffer = PtyTerminalBuffer(maxLines = 600)

    private val _terminalLines = MutableStateFlow<List<String>>(
        listOf(
            "\u001B[32mcolab-term\u001B[0m • Connect a Colab runtime above to attach a live root bash PTY."
        )
    )
    val terminalLines: StateFlow<List<String>> = _terminalLines.asStateFlow()

    val terminalConnectionStatus: StateFlow<TerminalConnectionStatus> =
        jupyterClient.terminalConnectionStatus

    val isKernelReconnecting: StateFlow<Boolean> = jupyterClient.isKernelReconnecting

    private val _terminalEntries = MutableStateFlow<List<TerminalEntry>>(
        listOf(
            TerminalEntry(
                text = "Colab VM Shell ready. Connect a runtime to execute bash commands.",
                isCommand = false
            )
        )
    )
    val terminalEntries: StateFlow<List<TerminalEntry>> = _terminalEntries.asStateFlow()

    private val _mcpServerState = MutableStateFlow<McpServerState>(McpServerState.Stopped)
    val mcpServerState: StateFlow<McpServerState> = _mcpServerState.asStateFlow()

    private val _tunnelState = MutableStateFlow<TunnelState>(TunnelState.Stopped)
    val tunnelState: StateFlow<TunnelState> = _tunnelState.asStateFlow()

    private val _workspaceEvents = MutableSharedFlow<WorkspaceEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val workspaceEvents: SharedFlow<WorkspaceEvent> = _workspaceEvents.asSharedFlow()

    private val _pendingApproval = MutableStateFlow<PendingExecutionApproval?>(null)
    val pendingApproval: StateFlow<PendingExecutionApproval?> = _pendingApproval.asStateFlow()

    private val approvalWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val msgIdToCellId = ConcurrentHashMap<String, String>()
    private val msgIdToDeferred = ConcurrentHashMap<String, CompletableDeferred<CellExecutionResult>>()
    private val msgIdStartTime = ConcurrentHashMap<String, Long>()
    private val lastKernelActivityAtMs = ConcurrentHashMap<String, Long>()
    private val executionEpoch = AtomicLong(0L)
    private val runtimeSessionEpoch = AtomicLong(0L)
    private val activeExecutionJob = AtomicReference<Job?>(null)
    private val activeExecutionSessionEpoch = AtomicLong(-1L)
    private val activeExecutionCellId = AtomicReference<String?>(null)
    private val queuedCellJobs = ConcurrentHashMap<String, Job>()
    private val widgetTracker = JupyterWidgetTracker()

    private val _refreshingCellIds = MutableStateFlow<Set<String>>(emptySet())
    val refreshingCellIds: StateFlow<Set<String>> = _refreshingCellIds.asStateFlow()

    private val tokenRenewalMutex = Mutex()
    private var tokenRenewalJob: Job? = null
    private var driveTokenRenewalJob: Job? = null
    private var kernelReconnectJob: Job? = null
    private var vmHeartbeatJob: Job? = null
    @Volatile
    private var lastKernelExecOrPulseAtMs: Long = 0L
    @Volatile
    private var outputTeeInstalledKernelId: String? = null
    @Volatile
    private var isDriveBridgeActive: Boolean = false

    val accountStatus: StateFlow<AccountStatus> = combine(
        if (accountId != null) authRepository.observeAccountStatus(accountId) else authRepository.accountStatus,
        preferencesRepository.preferencesFlow
    ) { account, prefs ->
        account.copy(
            gcpQuotaProject = prefs.gcpQuotaProject,
            oauthClientId = prefs.oauthClientId
        )
    }.stateIn(
        scope,
        SharingStarted.Eagerly,
        if (accountId != null) authRepository.getAccountStatus(accountId) else authRepository.accountStatus.value
    )

    val auditLogs: StateFlow<List<McpAuditLog>> = database.mcpAuditDao()
        .observeAuditLogs()
        .map { entities ->
            entities.map {
                McpAuditLog(
                    id = it.id,
                    timestampMs = it.timestampMs,
                    method = it.method,
                    toolName = it.toolName,
                    argsSummary = it.argsSummary,
                    durationMs = it.durationMs,
                    status = it.status
                )
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        restoreCachedNotebook()
        observeJupyterIopub()
        observeTerminalStream()
    }

    private fun observeTerminalStream() {
        scope.launch {
            jupyterClient.terminalOutputChunks.collect { chunk ->
                ptyBuffer.appendChunk(chunk)
                _terminalLines.value = ptyBuffer.snapshotLines()
            }
        }
    }

    private fun cachedNotebookKey(): String = if (accountId != null) "session_nb_$accountId" else _notebook.value.id

    private fun restoreCachedNotebook() {
        scope.launch {
            val cached = if (accountId != null) {
                database.cachedNotebookDao().getNotebookById("session_nb_$accountId")
            } else {
                database.cachedNotebookDao().getLatestNotebook()
            }
            if (cached != null) {
                docMutex.withLock {
                    val current = _notebook.value
                    val untouched = !current.isDirty && current.cells.all {
                        it.outputs.isEmpty() && it.state == CellExecState.IDLE
                    }
                    if (untouched) {
                        runCatching {
                            val restored = IpynbSerializer.fromIpynbJson(
                                rawJson = cached.ipynbJson,
                                name = cached.name,
                                path = cached.remotePath,
                                id = cached.id
                            ).copy(isDirty = cached.isDirty, updatedAtMs = cached.updatedAtMs)
                            _notebook.value = restored
                        }
                    }
                }
            }
        }
    }

    private fun observeJupyterIopub() {
        scope.launch {
            jupyterClient.iopubEvents.collect { event ->
                val msgId = event.parentMsgId
                if (msgId.isNotBlank()) {
                    val now = System.currentTimeMillis()
                    lastKernelActivityAtMs[msgId] = now
                    lastKernelExecOrPulseAtMs = now
                }
                val cellId = msgIdToCellId[msgId]

                when (event) {
                    is JupyterIopubEvent.InputRequest -> {
                        if (cellId != null) {
                            updateCellInternal(cellId) {
                                it.copy(
                                    activeInputPrompt = event.prompt.ifBlank { "Input requested:" },
                                    isInputPassword = event.password
                                )
                            }
                            emitEvent(ActorSource.USER_GUI, "Input requested: ${event.prompt.take(60)}")
                        }
                    }
                    is JupyterIopubEvent.ColabRequest -> {
                        val isDriveAuth = event.requestType == "request_auth" &&
                            event.requestPayload.optString("authType") == "dfs_ephemeral"
                        val errMsg = if (isDriveAuth) {
                            "Native Colab DriveFS auth requires browser cookies. Tap Mount Drive in Colab MCP to mount /content/drive/MyDrive via OAuth."
                        } else {
                            "Colab frontend RPC '${event.requestType}' is unavailable in mobile client."
                        }
                        if (event.colabMsgId > 0) {
                            jupyterClient.sendColabReply(
                                parentHeader = event.header,
                                colabMsgId = event.colabMsgId,
                                error = errMsg
                            )
                        }
                        if (isDriveAuth) {
                            emitEvent(
                                ActorSource.USER_GUI,
                                "Native drive.mount() needs browser cookies — tap Mount Drive for OAuth Drive mount"
                            )
                        }
                    }
                    is JupyterIopubEvent.ExecuteInput -> {
                        if (cellId != null) {
                            updateCellInternal(cellId) { it.copy(executionCount = event.executionCount) }
                        }
                    }
                    is JupyterIopubEvent.Output -> {
                        val rawIncoming = event.output
                        val did = rawIncoming.displayId
                        val incoming = if (did != null &&
                            did.startsWith("ipywidget:") &&
                            cellId != null &&
                            rawIncoming is CellOutput.TextResult
                        ) {
                            val liveText = widgetTracker.registerDisplayWidget(
                                widgetModelId = did.removePrefix("ipywidget:"),
                                cellId = cellId
                            )
                            if (!liveText.isNullOrBlank()) rawIncoming.copy(text = liveText) else rawIncoming
                        } else {
                            rawIncoming
                        }

                        if (event.isUpdate && did != null) {
                            _notebook.update { doc ->
                                doc.copy(cells = doc.cells.map { cell ->
                                    val idx = cell.outputs.indexOfFirst { it.displayId == did }
                                    if (idx >= 0) {
                                        val replaced = cell.outputs.toMutableList().apply { set(idx, incoming) }
                                        cell.copy(outputs = replaced)
                                    } else cell
                                })
                            }
                        } else if (cellId != null) {
                            updateCellInternal(cellId) { cell ->
                                val newState = if (incoming is CellOutput.ErrorOutput) CellExecState.ERROR else cell.state
                                val existingIdx = if (did != null) {
                                    cell.outputs.indexOfFirst { it.displayId == did }
                                } else -1
                                val updatedOutputs = when {
                                    existingIdx >= 0 -> {
                                        cell.outputs.toMutableList().apply { set(existingIdx, incoming) }
                                    }
                                    incoming is CellOutput.Stream -> {
                                        val last = cell.outputs.lastOrNull()
                                        if (last is CellOutput.Stream && last.name == incoming.name) {
                                            val merged = mergeJupyterStreamText(last.text, incoming.text)
                                            cell.outputs.dropLast(1) + last.copy(text = merged)
                                        } else {
                                            cell.outputs + incoming.copy(text = mergeJupyterStreamText("", incoming.text))
                                        }
                                    }
                                    else -> cell.outputs + incoming
                                }
                                cell.copy(outputs = updatedOutputs, state = newState)
                            }
                        }
                    }
                    is JupyterIopubEvent.CommOpen -> {
                        widgetTracker.onCommOpen(
                            commId = event.commId,
                            targetName = event.targetName,
                            data = event.data,
                            cellId = cellId
                        )
                    }
                    is JupyterIopubEvent.CommMsg -> {
                        val update = widgetTracker.onCommMsg(
                            commId = event.commId,
                            data = event.data,
                            fallbackCellId = cellId ?: activeExecutionCellId.get()
                        )
                        if (update != null) {
                            val now = System.currentTimeMillis()
                            msgIdToCellId.entries
                                .filter { it.value == update.cellId }
                                .forEach { lastKernelActivityAtMs[it.key] = now }
                            val widgetDisplayId = "ipywidget:${update.rootWidgetId}"
                            updateCellInternal(update.cellId) { cell ->
                                val idx = cell.outputs.indexOfFirst { it.displayId == widgetDisplayId }
                                if (idx >= 0) {
                                    val cur = cell.outputs[idx]
                                    val updatedItem = if (cur is CellOutput.TextResult) {
                                        if (cur.text == update.renderedText) cur else cur.copy(text = update.renderedText)
                                    } else {
                                        CellOutput.TextResult(text = update.renderedText, displayId = widgetDisplayId)
                                    }
                                    if (updatedItem === cur) {
                                        cell
                                    } else {
                                        val replaced = cell.outputs.toMutableList().apply { set(idx, updatedItem) }
                                        cell.copy(outputs = replaced)
                                    }
                                } else {
                                    cell.copy(
                                        outputs = cell.outputs + CellOutput.TextResult(
                                            text = update.renderedText,
                                            displayId = widgetDisplayId
                                        )
                                    )
                                }
                            }
                        }
                    }
                    is JupyterIopubEvent.CommClose -> {
                        widgetTracker.onCommClose(event.commId)
                    }
                    is JupyterIopubEvent.ClearOutput -> {
                        if (cellId != null) {
                            updateCellInternal(cellId) { it.copy(outputs = emptyList()) }
                        }
                    }
                    is JupyterIopubEvent.KernelStatus -> {
                        updateKernelStatus(event.state)
                        if (event.state == "idle" && cellId != null) {
                            completeCellExecution(msgId, cellId)
                        }
                    }
                    is JupyterIopubEvent.ExecuteReply -> {
                        if (cellId != null) {
                            if (event.executionCount != null) {
                                updateCellInternal(cellId) { it.copy(executionCount = event.executionCount) }
                            }
                            if (event.status == "error" && !event.evalue.isNullOrBlank()) {
                                updateCellInternal(cellId) { cell ->
                                    val hasErr = cell.outputs.any { it is CellOutput.ErrorOutput }
                                    if (hasErr) cell
                                    else cell.copy(
                                        state = CellExecState.ERROR,
                                        outputs = cell.outputs + CellOutput.ErrorOutput(
                                            ename = event.ename ?: "ExecutionError",
                                            evalue = event.evalue,
                                            traceback = event.traceback
                                        )
                                    )
                                }
                            }
                            // Complete quickly after execute_reply if status:idle frame wasn't forwarded
                            scope.launch {
                                delay(250L)
                                if (msgIdToDeferred.containsKey(msgId)) {
                                    completeCellExecution(msgId, cellId)
                                }
                            }
                        }
                    }
                    is JupyterIopubEvent.ConnectionError -> {
                        val runtime = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime
                        val kernelId = runtime?.kernelId
                        val hasPendingExecutions = msgIdToDeferred.isNotEmpty()
                        if (!kernelId.isNullOrBlank() && _runtimeState.value is RuntimeSessionState.Connected) {
                            if (hasPendingExecutions) {
                                // Keep running cell state, timer, and outputs intact while reconnecting indefinitely
                                emitEvent(ActorSource.USER_GUI, "Connection interrupted — reconnecting to VM kernel...")
                            }
                            if (kernelReconnectJob?.isActive != true) {
                                val reconnectSessionEpoch = runtimeSessionEpoch.get()
                                kernelReconnectJob = scope.launch {
                                    var authAlertSent = false
                                    while (_runtimeState.value is RuntimeSessionState.Connected &&
                                        reconnectSessionEpoch == runtimeSessionEpoch.get()
                                    ) {
                                        val curRuntime = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime
                                            ?: break
                                        val curKernelId = curRuntime.kernelId ?: break

                                        val tokenRes = refreshProxyTokenNow(curRuntime)
                                        if (reconnectSessionEpoch != runtimeSessionEpoch.get()) break
                                        var authBlocked = false
                                        var runtimeGone = false
                                        tokenRes.onFailure { err ->
                                            if (err is AuthExpiredException) {
                                                authBlocked = true
                                                if (!authAlertSent) {
                                                    authAlertSent = true
                                                    emitEvent(
                                                        ActorSource.USER_GUI,
                                                        "Credentials expired — tap Refresh Auth to keep VM connected"
                                                    )
                                                }
                                            } else {
                                                val msg = (err.message ?: "").lowercase()
                                                if (msg.contains("404") || msg.contains("410") || msg.contains("not_found") || msg.contains("not found")) {
                                                    runtimeGone = confirmRuntimeEndedOnServer(curRuntime.runtimeId)
                                                }
                                            }
                                        }
                                        if (tokenRes.isSuccess) {
                                            authAlertSent = false
                                        }

                                        if (reconnectSessionEpoch != runtimeSessionEpoch.get()) break

                                        if (runtimeGone) {
                                            cleanupLocalRuntimeSession("Colab VM ended on server")
                                            _runtimeState.value = RuntimeSessionState.Disconnected
                                            emitEvent(ActorSource.USER_GUI, "Colab VM ended — disconnected")
                                            break
                                        }

                                        if (authBlocked) {
                                            delay(10_000L)
                                            continue
                                        }

                                        val reconnected = jupyterClient.reconnectKernelWithBackoff(
                                            curKernelId,
                                            maxAttempts = if (msgIdToDeferred.isNotEmpty()) 6 else 4
                                        )
                                        if (reconnectSessionEpoch != runtimeSessionEpoch.get()) break
                                        if (reconnected) {
                                            if (hasPendingExecutions) {
                                                emitEvent(ActorSource.USER_GUI, "Reconnected to VM kernel")
                                            }
                                            val kernelExecState = jupyterClient.getKernelExecutionState(curKernelId)
                                            if (kernelExecState == "idle" && msgIdToDeferred.isNotEmpty()) {
                                                // Cell finished on Colab VM while socket was offline: complete gracefully
                                                val pendingIds = msgIdToDeferred.keys.toList()
                                                for (pendingMsgId in pendingIds) {
                                                    val targetCellId = msgIdToCellId[pendingMsgId]
                                                    if (targetCellId != null) {
                                                        completeCellExecution(pendingMsgId, targetCellId)
                                                    }
                                                }
                                            }
                                            break
                                        }
                                        delay(if (msgIdToDeferred.isNotEmpty()) 4_000L else 10_000L)
                                    }
                                }
                            }
                        } else {
                            emitEvent(ActorSource.USER_GUI, "Kernel channel notice: ${event.message}")
                        }
                    }
                }
            }
        }
    }

    private fun completeCellExecution(msgId: String, cellId: String) {
        val waiter = msgIdToDeferred.remove(msgId) ?: return
        msgIdToCellId.remove(msgId)
        lastKernelActivityAtMs.remove(msgId)
        val now = System.currentTimeMillis()
        lastKernelExecOrPulseAtMs = now
        val startMs = msgIdStartTime.remove(msgId) ?: now
        val duration = (now - startMs).coerceAtLeast(1L)
        var finishedCell: NotebookCell? = null
        updateCellInternal(cellId) { cell ->
            val finalState = if (cell.state == CellExecState.ERROR) CellExecState.ERROR else CellExecState.IDLE
            cell.copy(
                state = finalState,
                activeEditor = null,
                executionStartedAtMs = null,
                lastExecutionDurationMs = duration,
                activeInputPrompt = null,
                isInputPassword = false
            ).also { finishedCell = it }
        }
        finishedCell?.let { fc ->
            waiter.complete(
                CellExecutionResult(
                    cellId = fc.cellId,
                    executionCount = fc.executionCount,
                    state = fc.state,
                    outputs = fc.outputs,
                    durationMs = duration
                )
            )
        }
        scope.launch { persistCurrentNotebook() }
    }

    private fun abortAllPendingExecutions(reason: String, markRunningAsError: Boolean = true) {
        executionEpoch.incrementAndGet()
        val cancelErr = CancellationException(reason)
        val queuedSnapshot = queuedCellJobs.values.toList()
        queuedCellJobs.clear()
        queuedSnapshot.forEach { it.cancel(cancelErr) }

        val pendingIds = msgIdToDeferred.keys.toList()
        for (msgId in pendingIds) {
            val waiter = msgIdToDeferred.remove(msgId)
            msgIdToCellId.remove(msgId)
            msgIdStartTime.remove(msgId)
            lastKernelActivityAtMs.remove(msgId)
            waiter?.completeExceptionally(cancelErr)
        }
        activeExecutionCellId.set(null)
        activeExecutionJob.getAndSet(null)?.cancel(cancelErr)
        val now = System.currentTimeMillis()
        var changed = false
        _notebook.update { doc ->
            val newCells = doc.cells.map { cell ->
                when (cell.state) {
                    CellExecState.QUEUED -> {
                        changed = true
                        cell.copy(
                            state = CellExecState.IDLE,
                            activeEditor = null,
                            executionStartedAtMs = null,
                            activeInputPrompt = null,
                            isInputPassword = false
                        )
                    }
                    CellExecState.RUNNING -> {
                        changed = true
                        val dur = cell.executionStartedAtMs?.let { (now - it).coerceAtLeast(1L) }
                        cell.copy(
                            state = if (markRunningAsError) CellExecState.ERROR else CellExecState.IDLE,
                            activeEditor = null,
                            executionStartedAtMs = null,
                            lastExecutionDurationMs = dur ?: cell.lastExecutionDurationMs,
                            activeInputPrompt = null,
                            isInputPassword = false,
                            outputs = if (markRunningAsError) {
                                cell.outputs + CellOutput.ErrorOutput(
                                    ename = "ExecutionStopped",
                                    evalue = reason,
                                    traceback = emptyList()
                                )
                            } else {
                                cell.outputs
                            }
                        )
                    }
                    else -> cell
                }
            }
            if (changed) doc.copy(cells = newCells) else doc
        }
        if (changed) {
            scope.launch { persistCurrentNotebook() }
        }
    }

    // --- Account & Runtime Actions ---

    fun clearRuntimeError() {
        if (_runtimeState.value is RuntimeSessionState.Error) {
            _runtimeState.value = RuntimeSessionState.Disconnected
        }
    }

    suspend fun refreshAccountAndSpecs(): Result<Unit> {
        val tierRes = colabControlApi.getSubscriptionTier()
        val specsRes = colabControlApi.listRuntimeSpecs()
        specsRes.getOrNull()?.let { specs ->
            if (specs.isNotEmpty()) _runtimeSpecs.value = specs
        }
        return if (tierRes.isSuccess) Result.success(Unit)
        else Result.failure(tierRes.exceptionOrNull() ?: IllegalStateException("Failed to refresh account"))
    }

    suspend fun refreshRemoteRuntimes(): Result<List<ActiveRuntime>> {
        val res = colabControlApi.listActiveRuntimes()
        res.onSuccess { list -> _remoteRuntimes.value = list }
        return res
    }

    /**
     * Checks if this account already has an active remote Colab VM and attaches to it.
     * Never creates/provisions a new VM. Returns true if attached to an existing VM, false otherwise.
     */
    suspend fun connectToExistingRuntimeIfAny(
        actor: ActorSource = ActorSource.USER_GUI
    ): Result<Boolean> {
        if (_runtimeState.value !is RuntimeSessionState.Disconnected) {
            return Result.success(_runtimeState.value is RuntimeSessionState.Connected)
        }
        val listRes = refreshRemoteRuntimes()
        if (listRes.isFailure) {
            return Result.failure(listRes.exceptionOrNull() ?: IllegalStateException("Failed to check existing VMs"))
        }
        val existing = listRes.getOrDefault(emptyList())
        val firstVm = existing.firstOrNull() ?: return Result.success(false)
        // Double-check state didn't change while fetching
        if (_runtimeState.value !is RuntimeSessionState.Disconnected) {
            return Result.success(_runtimeState.value is RuntimeSessionState.Connected)
        }
        return attachToRuntime(firstVm, actor).map { true }
    }

    suspend fun attachToRuntime(
        existingRuntime: ActiveRuntime,
        actor: ActorSource = ActorSource.USER_GUI
    ): Result<ActiveRuntime> {
        val currentConnectedId = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime?.runtimeId
        if (currentConnectedId != existingRuntime.runtimeId) {
            cleanupLocalRuntimeSession("Switching to ${existingRuntime.label}")
        }
        _runtimeState.value = RuntimeSessionState.Provisioning(
            accelerator = existingRuntime.accelerator,
            message = "Reconnecting to existing ${existingRuntime.label} runtime..."
        )
        emitEvent(actor, "Reattaching to ${existingRuntime.label}...")

        val freshRes = colabControlApi.getRuntime(existingRuntime.runtimeId)
        val runtime = freshRes.fold(
            onSuccess = { it },
            onFailure = { err ->
                if (err is AuthExpiredException || existingRuntime.proxyUrl.isBlank() || existingRuntime.proxyToken.isBlank()) {
                    val msg = err.message ?: "Failed to inspect existing runtime"
                    _runtimeState.value = RuntimeSessionState.Error(msg)
                    emitEvent(actor, msg)
                    return Result.failure(err)
                }
                existingRuntime
            }
        )

        if (runtime.proxyUrl.isBlank() || runtime.proxyToken.isBlank()) {
            val msg = "Existing runtime (${runtime.runtimeId}) has no proxy endpoint/token yet."
            _runtimeState.value = RuntimeSessionState.Error(msg)
            emitEvent(actor, msg)
            return Result.failure(IllegalStateException(msg))
        }

        return connectJupyterToRuntime(runtime, actor, isReattach = true)
    }

    suspend fun terminateRemoteRuntime(
        runtimeId: String,
        actor: ActorSource = ActorSource.USER_GUI
    ): Result<Unit> {
        val currentState = _runtimeState.value
        val connectedId = (currentState as? RuntimeSessionState.Connected)?.runtime?.runtimeId
        if (connectedId == runtimeId || currentState !is RuntimeSessionState.Connected) {
            cleanupLocalRuntimeSession("Colab runtime terminated")
            _runtimeState.value = RuntimeSessionState.Disconnected
        }
        val res = colabControlApi.deleteRuntime(runtimeId)
        res.onSuccess {
            _remoteRuntimes.update { list -> list.filterNot { it.runtimeId == runtimeId } }
            emitEvent(actor, "Terminated Colab runtime ${runtimeId.take(10)}")
        }
        return res
    }

    suspend fun provisionRuntime(
        accelerator: String,
        variant: String = "VARIANT_CPU",
        actor: ActorSource = ActorSource.USER_GUI,
        shape: String = "SHAPE_STANDARD",
        replaceExisting: Boolean = false
    ): Result<ActiveRuntime> {
        val previousConnected = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime
        if (replaceExisting) {
            cleanupLocalRuntimeSession("Replacing Colab runtime")
        }
        _runtimeState.value = RuntimeSessionState.Provisioning(
            accelerator = accelerator,
            message = "Checking active Colab runtimes..."
        )
        emitEvent(actor, "Checking existing runtimes for $accelerator...")

        val listRes = colabControlApi.listActiveRuntimes()
        if (listRes.isFailure && listRes.exceptionOrNull() is AuthExpiredException) {
            val err = listRes.exceptionOrNull()!!
            val msg = err.message ?: "Google credentials expired"
            _runtimeState.value = RuntimeSessionState.Error(msg)
            emitEvent(actor, msg)
            return Result.failure(err)
        }

        val existingList = listRes.getOrDefault(emptyList())
        _remoteRuntimes.value = existingList

        if (!replaceExisting) {
            val matching = existingList.firstOrNull { rt ->
                rt.accelerator.equals(accelerator, ignoreCase = true) &&
                    rt.shape.equals(shape, ignoreCase = true)
            }
            if (matching != null) {
                if (previousConnected != null && previousConnected.runtimeId != matching.runtimeId) {
                    cleanupLocalRuntimeSession("Switching Colab runtime")
                }
                return attachToRuntime(matching, actor)
            }
        } else if (existingList.isNotEmpty()) {
            _runtimeState.value = RuntimeSessionState.Provisioning(
                accelerator = accelerator,
                message = "Terminating previous Colab runtime..."
            )
            for (oldRt in existingList) {
                terminateRemoteRuntime(oldRt.runtimeId, actor)
            }
            _runtimeState.value = RuntimeSessionState.Provisioning(
                accelerator = accelerator,
                message = "Requesting $accelerator runtime from Colab..."
            )
        }

        if (previousConnected != null || existingList.isEmpty()) {
            cleanupLocalRuntimeSession("Starting new $accelerator runtime")
        }

        _runtimeState.value = RuntimeSessionState.Provisioning(
            accelerator = accelerator,
            message = "Requesting $accelerator runtime from Colab..."
        )
        emitEvent(actor, "Provisioning $accelerator runtime...")

        val runtimeRes = colabControlApi.createRuntime(accelerator, variant, shape)
        if (runtimeRes.isFailure) {
            val err = runtimeRes.exceptionOrNull()!!
            val refreshedList = colabControlApi.listActiveRuntimes().getOrNull()
            if (refreshedList != null) {
                _remoteRuntimes.value = refreshedList
            }
            val activeExisting = (refreshedList ?: existingList).firstOrNull()
            val errMsg = if (activeExisting != null && err !is AuthExpiredException) {
                "Existing ${activeExisting.label} runtime (${activeExisting.runtimeId.take(10)}) is still active on Colab (${err.message}). Reconnect to it or terminate it in the Hardware Picker."
            } else {
                err.message ?: "Provisioning failed"
            }
            _runtimeState.value = RuntimeSessionState.Error(errMsg)
            emitEvent(actor, "VM provisioning failed: $errMsg")
            return Result.failure(IllegalStateException(errMsg, err))
        }

        val runtime = runtimeRes.getOrThrow()
        if (runtime.proxyUrl.isBlank() || runtime.proxyToken.isBlank()) {
            val msg = "VM assigned (${runtime.runtimeId}), but proxy endpoint/token was missing."
            _runtimeState.value = RuntimeSessionState.Error(msg)
            emitEvent(actor, msg)
            return Result.failure(IllegalStateException(msg))
        }

        return connectJupyterToRuntime(runtime, actor, isReattach = false)
    }

    private suspend fun connectJupyterToRuntime(
        initialRuntime: ActiveRuntime,
        actor: ActorSource,
        isReattach: Boolean
    ): Result<ActiveRuntime> {
        cleanupLocalRuntimeSession("Connecting to ${initialRuntime.label}")
        _runtimeState.value = RuntimeSessionState.Provisioning(
            accelerator = initialRuntime.accelerator,
            message = if (isReattach) "Reattaching to Jupyter kernel..." else "Opening Jupyter session & kernel WebSocket..."
        )

        jupyterClient.configure(initialRuntime.proxyUrl, initialRuntime.proxyToken)
        val sessionRes = jupyterClient.attachOrCreateSession(_notebook.value.name)
        if (sessionRes.isFailure) {
            val err = sessionRes.exceptionOrNull()
            val msg = "VM active, but Jupyter connection failed: ${err?.message ?: "Unknown error"}"
            _runtimeState.value = RuntimeSessionState.Error(msg)
            emitEvent(actor, msg)
            return Result.failure(err ?: IllegalStateException(msg))
        }

        val handle = sessionRes.getOrThrow()
        val liveKernelState = jupyterClient.getKernelExecutionState(handle.kernelId) ?: "idle"
        val runtime = initialRuntime.copy(
            sessionId = handle.sessionId,
            kernelId = handle.kernelId,
            kernelState = liveKernelState
        )
        val sessionEpoch = runtimeSessionEpoch.incrementAndGet()
        lastKernelExecOrPulseAtMs = System.currentTimeMillis()
        _runtimeState.value = RuntimeSessionState.Connected(runtime)
        _remoteRuntimes.update { current ->
            (listOf(runtime) + current.filterNot { it.runtimeId == runtime.runtimeId })
        }
        scheduleProxyTokenRenewal(runtime, sessionEpoch)
        startVmActivityHeartbeat(sessionEpoch)
        if (isReattach) {
            scope.launch {
                val hasConf = jupyterClient.runTerminalCommand("test -f /root/.config/colab_drive/.drive_token.json && echo DRIVE_BRIDGE_PRESENT")
                    .getOrNull()?.contains("DRIVE_BRIDGE_PRESENT") == true
                if (hasConf) {
                    isDriveBridgeActive = true
                    var resumedExpiry = 0L
                    authRepository.getDriveMountTokenInfo(forceRefresh = false, accountId = accountId)?.let { info ->
                        if (info.hasDriveScope) {
                            resumedExpiry = info.expiresAtMs
                            pushDriveCredentialsToVm(info)
                        }
                    }
                    scheduleDriveTokenRenewal(resumedExpiry)
                }
            }
        }
        emitEvent(actor, if (isReattach) "Reattached to ${runtime.label} ($liveKernelState)" else "${runtime.label} connected")
        listFiles("", actor)
        // Some Jupyter servers are rooted at `/` instead of `/content`; the first
        // listing then shows filesystem folders (bin, etc, …) next to `content`.
        // Detect that shape so the file manager always enters at /content.
        val firstListing = _files.value
        val filesystemEntryNames = setOf(
            "bin", "etc", "usr", "var", "opt", "home", "root", "proc", "sys",
            "dev", "lib", "lib64", "sbin", "boot", "run", "srv", "tmp", "mnt", "media"
        )
        if (firstListing.any { it.type == "directory" && it.name == "content" } &&
            firstListing.count { it.name in filesystemEntryNames } >= 3
        ) {
            jupyterClient.markFilesystemRooted()
            listFiles("", actor)
        }
        scope.launch { connectInteractiveTerminal() }
        return Result.success(runtime)
    }

    suspend fun disconnectRuntime(actor: ActorSource = ActorSource.USER_GUI): Result<Unit> {
        val current = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime
        cleanupLocalRuntimeSession("Disconnected from ${current?.label ?: "Colab VM"}")
        _runtimeState.value = RuntimeSessionState.Disconnected
        if (current != null) {
            val res = colabControlApi.deleteRuntime(current.runtimeId)
            res.onSuccess {
                _remoteRuntimes.update { list -> list.filterNot { it.runtimeId == current.runtimeId } }
            }
            emitEvent(actor, "Disconnected ${current.label}")
            return res
        }
        return Result.success(Unit)
    }

    private fun cleanupLocalRuntimeSession(reason: String) {
        runtimeSessionEpoch.incrementAndGet()
        tokenRenewalJob?.cancel()
        tokenRenewalJob = null
        vmHeartbeatJob?.cancel()
        vmHeartbeatJob = null
        driveTokenRenewalJob?.cancel()
        driveTokenRenewalJob = null
        kernelReconnectJob?.cancel()
        kernelReconnectJob = null
        isDriveBridgeActive = false
        outputTeeInstalledKernelId = null
        widgetTracker.clear()
        jupyterClient.disconnect()
        _files.value = emptyList()
        abortAllPendingExecutions(reason)
    }

    fun onNetworkConnectivityRestored() {
        val connected = _runtimeState.value as? RuntimeSessionState.Connected ?: return
        val sessionEpoch = runtimeSessionEpoch.get()
        scope.launch {
            if (sessionEpoch != runtimeSessionEpoch.get()) return@launch
            refreshProxyTokenNow(connected.runtime)
            val kernelId = connected.runtime.kernelId
            if (!kernelId.isNullOrBlank() && !jupyterClient.isKernelConnected()) {
                jupyterClient.reconnectKernelWithBackoff(kernelId, maxAttempts = 4)
            }
        }
    }

    private suspend fun refreshProxyTokenNow(curRuntime: ActiveRuntime): Result<ActiveRuntime> =
        tokenRenewalMutex.withLock {
            val latestRuntime = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime
                ?.takeIf { it.runtimeId == curRuntime.runtimeId }
                ?: curRuntime
            val refreshRes = colabControlApi.getRuntime(latestRuntime.runtimeId)
            refreshRes.onSuccess { refreshed ->
                if (refreshed.proxyToken.isNotBlank()) {
                    jupyterClient.updateProxyToken(refreshed.proxyToken)
                    _runtimeState.update { state ->
                        val cur = state as? RuntimeSessionState.Connected ?: return@update state
                        if (cur.runtime.runtimeId != latestRuntime.runtimeId) return@update state
                        RuntimeSessionState.Connected(
                            cur.runtime.copy(
                                proxyToken = refreshed.proxyToken,
                                proxyTokenExpireTimeMs = refreshed.proxyTokenExpireTimeMs
                            )
                        )
                    }
                }
            }
            refreshRes
        }

    private suspend fun confirmRuntimeEndedOnServer(runtimeId: String): Boolean {
        val singleCheck = colabControlApi.getRuntime(runtimeId)
        if (singleCheck.isSuccess || singleCheck.exceptionOrNull() is AuthExpiredException) {
            return false
        }
        val firstList = colabControlApi.listActiveRuntimes()
        if (firstList.isFailure) return false
        if (firstList.getOrNull()?.any { it.runtimeId == runtimeId } == true) return false

        // Wait briefly and double-check so transient control-plane glitches never falsely drop the VM
        delay(2_500L)
        val secondList = colabControlApi.listActiveRuntimes()
        if (secondList.isFailure) return false
        return secondList.getOrNull()?.none { it.runtimeId == runtimeId } == true
    }

    private fun startVmActivityHeartbeat(sessionEpoch: Long) {
        vmHeartbeatJob?.cancel()
        vmHeartbeatJob = scope.launch {
            while (_runtimeState.value is RuntimeSessionState.Connected &&
                sessionEpoch == runtimeSessionEpoch.get()
            ) {
                delay(45_000L)
                if (sessionEpoch != runtimeSessionEpoch.get()) break
                val curRuntime = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime ?: break
                val kernelId = curRuntime.kernelId

                val pingRes = jupyterClient.pingRuntimeProxyActivity(kernelId)
                if (sessionEpoch != runtimeSessionEpoch.get()) break

                if (pingRes.httpCode == 401 || pingRes.httpCode == 403) {
                    refreshProxyTokenNow(curRuntime)
                } else if (pingRes.kernelExecutionState != null) {
                    updateKernelStatus(pingRes.kernelExecutionState)
                } else if (!pingRes.isReachable && pingRes.httpCode == 404) {
                    if (confirmRuntimeEndedOnServer(curRuntime.runtimeId) &&
                        sessionEpoch == runtimeSessionEpoch.get()
                    ) {
                        cleanupLocalRuntimeSession("Colab VM ended on server")
                        _runtimeState.value = RuntimeSessionState.Disconnected
                        emitEvent(ActorSource.USER_GUI, "Colab VM ended — disconnected")
                        break
                    }
                }

                if (!kernelId.isNullOrBlank()) {
                    if (!jupyterClient.isKernelConnected()) {
                        runCatching { jupyterClient.ensureKernelConnected(kernelId) }
                    }
                    if (jupyterClient.isKernelConnected()) {
                        jupyterClient.sendKernelInfoRequest()

                        // Only pulse kernel execution when truly idle for >= 3 minutes so Jupyter's
                        // cull_idle_timeout stays reset without interfering with user runs or variables
                        val now = System.currentTimeMillis()
                        val idleMs = now - lastKernelExecOrPulseAtMs
                        val latestState = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime?.kernelState
                        if (idleMs >= 180_000L &&
                            msgIdToDeferred.isEmpty() &&
                            activeExecutionJob.get()?.isActive != true &&
                            latestState != "busy"
                        ) {
                            if (jupyterClient.sendSilentExecuteRequest("pass")) {
                                lastKernelExecOrPulseAtMs = now
                            }
                        }
                    }
                }
            }
        }
    }

    private fun scheduleProxyTokenRenewal(initialRuntime: ActiveRuntime, sessionEpoch: Long) {
        tokenRenewalJob?.cancel()
        tokenRenewalJob = scope.launch {
            var authNoticeShown = false
            while (_runtimeState.value is RuntimeSessionState.Connected &&
                sessionEpoch == runtimeSessionEpoch.get()
            ) {
                val state = _runtimeState.value as? RuntimeSessionState.Connected ?: break
                val now = System.currentTimeMillis()
                val expireMs = state.runtime.proxyTokenExpireTimeMs
                // Refresh 5 minutes before expiration, or every 90 seconds max
                val renewAt = expireMs - 5 * 60_000L
                val delayMs = (renewAt - now).coerceIn(25_000L, 90_000L)
                delay(delayMs)
                if (sessionEpoch != runtimeSessionEpoch.get()) break

                var transientRetryDelay = false
                val currentState = _runtimeState.value as? RuntimeSessionState.Connected ?: break
                val refreshRes = refreshProxyTokenNow(currentState.runtime)
                refreshRes.fold(
                    onSuccess = {
                        authNoticeShown = false
                    },
                    onFailure = { err ->
                        if (err is AuthExpiredException) {
                            if (!authNoticeShown) {
                                authNoticeShown = true
                                emitEvent(
                                    ActorSource.USER_GUI,
                                    "Google login expired — tap Refresh Auth to keep renewing VM proxy token"
                                )
                            }
                        } else {
                            transientRetryDelay = true
                        }
                    }
                )
                if (transientRetryDelay) {
                    delay(10_000L)
                }
            }
        }
    }

    // --- Notebook Document Actions (Mutex-guarded Single Source of Truth) ---

    suspend fun newNotebook(name: String, actor: ActorSource = ActorSource.USER_GUI): NotebookDocument =
        docMutex.withLock {
            val cleanName = if (name.endsWith(".ipynb")) name else "$name.ipynb"
            val doc = NotebookDocument(
                id = UUID.randomUUID().toString(),
                name = cleanName,
                path = null,
                cells = listOf(NotebookCell(type = CellType.CODE, source = "")),
                isDirty = false,
                lastModifiedBy = actor
            )
            _notebook.value = doc
            persistCurrentNotebook()
            emitEvent(actor, "Created notebook $cleanName")
            doc
        }

    suspend fun openNotebook(path: String, actor: ActorSource = ActorSource.USER_GUI): Result<NotebookDocument> {
        // The Notebook tab opens ONLY .ipynb files — everything else belongs
        // in the built-in viewers (CSV / code / image) in the Files tab.
        if (!path.endsWith(".ipynb", ignoreCase = true)) {
            return Result.failure(
                IllegalArgumentException(
                    "Only .ipynb notebooks can be opened in the Notebook tab: ${path.substringAfterLast("/")}"
                )
            )
        }
        val fileRes = jupyterClient.readFile(path)
        if (fileRes.isFailure) return Result.failure(fileRes.exceptionOrNull()!!)
        val (content, _) = fileRes.getOrThrow()
        return docMutex.withLock {
            runCatching {
                val name = path.substringAfterLast("/").ifBlank { "Notebook.ipynb" }
                val doc = IpynbSerializer.fromIpynbJson(content, name = name, path = path)
                    .copy(lastModifiedBy = actor)
                _notebook.value = doc
                persistCurrentNotebook()
                emitEvent(actor, "Opened $name")
                doc
            }
        }
    }

    suspend fun saveNotebook(path: String? = null, actor: ActorSource = ActorSource.USER_GUI): Result<String> {
        val current = _notebook.value
        val rawTargetPath = path ?: current.path ?: current.name
        val targetPath = if (rawTargetPath.endsWith(".ipynb", ignoreCase = true)) {
            rawTargetPath
        } else {
            "$rawTargetPath.ipynb"
        }
        val ipynb = IpynbSerializer.toIpynbJson(current)
        val hasRuntime = _runtimeState.value is RuntimeSessionState.Connected
        if (hasRuntime) {
            val res = jupyterClient.writeFile(targetPath, ipynb, isBase64 = false, type = "notebook")
            if (res.isFailure) return Result.failure(res.exceptionOrNull()!!)
        }
        docMutex.withLock {
            _notebook.update {
                it.copy(
                    path = targetPath,
                    name = targetPath.substringAfterLast("/"),
                    isDirty = false,
                    lastModifiedBy = actor,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            persistCurrentNotebook()
        }
        emitEvent(actor, "Saved notebook to $targetPath")
        return Result.success(targetPath)
    }

    suspend fun createCell(
        index: Int? = null,
        type: CellType = CellType.CODE,
        source: String = "",
        actor: ActorSource = ActorSource.USER_GUI
    ): NotebookCell = docMutex.withLock {
        val cell = NotebookCell(
            type = type,
            source = source,
            activeEditor = if (actor == ActorSource.MCP_AGENT) ActorSource.MCP_AGENT else null
        )
        _notebook.update { doc ->
            val mutable = doc.cells.toMutableList()
            val targetIdx = (index ?: mutable.size).coerceIn(0, mutable.size)
            mutable.add(targetIdx, cell)
            doc.copy(
                cells = mutable,
                isDirty = true,
                lastModifiedBy = actor,
                updatedAtMs = System.currentTimeMillis()
            )
        }
        recordCellHistory(cell.cellId, source, actor)
        persistCurrentNotebook()
        emitEvent(actor, "${actorLabel(actor)} added cell", cell.cellId)
        cell
    }

    suspend fun updateCell(
        cellId: String,
        source: String,
        actor: ActorSource = ActorSource.USER_GUI
    ): Result<NotebookCell> = docMutex.withLock {
        var updated: NotebookCell? = null
        _notebook.update { doc ->
            val newCells = doc.cells.map { cell ->
                if (cell.cellId == cellId) {
                    cell.copy(
                        source = source,
                        activeEditor = if (actor == ActorSource.MCP_AGENT) ActorSource.MCP_AGENT else null
                    ).also { updated = it }
                } else {
                    cell
                }
            }
            doc.copy(
                cells = newCells,
                isDirty = true,
                lastModifiedBy = actor,
                updatedAtMs = System.currentTimeMillis()
            )
        }
        val resultCell = updated ?: return@withLock Result.failure(NoSuchElementException("Cell $cellId not found"))
        recordCellHistory(cellId, source, actor)
        persistCurrentNotebook()
        if (actor == ActorSource.MCP_AGENT) {
            emitEvent(actor, "MCP Agent edited cell", cellId)
        }
        Result.success(resultCell)
    }

    suspend fun deleteCell(cellId: String, actor: ActorSource = ActorSource.USER_GUI): Result<Unit> =
        docMutex.withLock {
            val exists = _notebook.value.cells.any { it.cellId == cellId }
            if (!exists) return@withLock Result.failure(NoSuchElementException("Cell $cellId not found"))
            _notebook.update { doc ->
                val remaining = doc.cells.filterNot { it.cellId == cellId }
                doc.copy(
                    cells = remaining.ifEmpty { listOf(NotebookCell()) },
                    isDirty = true,
                    lastModifiedBy = actor,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            persistCurrentNotebook()
            emitEvent(actor, "${actorLabel(actor)} deleted cell")
            Result.success(Unit)
        }

    suspend fun moveCell(
        cellId: String,
        newIndex: Int,
        actor: ActorSource = ActorSource.USER_GUI
    ): Result<Unit> = docMutex.withLock {
        val currentCells = _notebook.value.cells.toMutableList()
        val oldIndex = currentCells.indexOfFirst { it.cellId == cellId }
        if (oldIndex < 0) return@withLock Result.failure(NoSuchElementException("Cell $cellId not found"))
        val item = currentCells.removeAt(oldIndex)
        val clamped = newIndex.coerceIn(0, currentCells.size)
        currentCells.add(clamped, item)
        _notebook.update {
            it.copy(
                cells = currentCells,
                isDirty = true,
                lastModifiedBy = actor,
                updatedAtMs = System.currentTimeMillis()
            )
        }
        persistCurrentNotebook()
        emitEvent(actor, "${actorLabel(actor)} moved cell to #${clamped + 1}", cellId)
        Result.success(Unit)
    }

    suspend fun clearOutputs(cellId: String? = null, actor: ActorSource = ActorSource.USER_GUI) =
        docMutex.withLock {
            _notebook.update { doc ->
                val updated = doc.cells.map { cell ->
                    if (cellId == null || cell.cellId == cellId) {
                        cell.copy(outputs = emptyList(), state = CellExecState.IDLE)
                    } else cell
                }
                doc.copy(cells = updated, isDirty = true, lastModifiedBy = actor)
            }
            persistCurrentNotebook()
        }

    // --- Execution & Kernel Control ---

    suspend fun runCell(
        cellId: String,
        timeoutSec: Int? = null,
        actor: ActorSource = ActorSource.USER_GUI
    ): Result<CellExecutionResult> {
        val cell = _notebook.value.cells.firstOrNull { it.cellId == cellId }
            ?: return Result.failure(NoSuchElementException("Cell $cellId not found"))

        if (cell.type == CellType.MARKDOWN) {
            return Result.success(
                CellExecutionResult(cellId, null, CellExecState.IDLE, emptyList(), 0L)
            )
        }

        // Guard against duplicate execution or wiping output of a cell that is already running/queued
        if (cell.state == CellExecState.RUNNING || cell.state == CellExecState.QUEUED ||
            msgIdToCellId.values.contains(cellId)
        ) {
            return Result.success(
                CellExecutionResult(
                    cellId = cellId,
                    executionCount = cell.executionCount,
                    state = cell.state,
                    outputs = cell.outputs,
                    durationMs = 0L
                )
            )
        }

        val connected = _runtimeState.value as? RuntimeSessionState.Connected
            ?: return Result.failure(
                IllegalStateException("No active Colab runtime connected. Open the Runtime Picker to connect a CPU/GPU/TPU VM first.")
            )

        var kernelId = connected.runtime.kernelId
        if (kernelId.isNullOrBlank()) {
            val sessionRes = jupyterClient.createSession(_notebook.value.name)
            if (sessionRes.isFailure) {
                val msg = "Kernel connection failed: ${sessionRes.exceptionOrNull()?.message ?: "No kernel attached"}"
                _runtimeState.value = RuntimeSessionState.Error(msg)
                return Result.failure(IllegalStateException(msg))
            }
            val handle = sessionRes.getOrThrow()
            kernelId = handle.kernelId
            _runtimeState.value = RuntimeSessionState.Connected(
                connected.runtime.copy(sessionId = handle.sessionId, kernelId = handle.kernelId, kernelState = "idle")
            )
        }

        val targetRuntimeId = connected.runtime.runtimeId
        val queuedAt = System.currentTimeMillis()
        val myEpoch = executionEpoch.get()
        val myConnEpoch = runtimeSessionEpoch.get()
        val callerJob = currentCoroutineContext()[Job]
        if (callerJob != null) {
            queuedCellJobs[cellId] = callerJob
        }

        updateCellInternal(cellId) {
            it.copy(
                state = CellExecState.QUEUED,
                activeEditor = if (actor == ActorSource.MCP_AGENT) ActorSource.MCP_AGENT else null,
                executionStartedAtMs = queuedAt,
                lastExecutionDurationMs = null
            )
        }

        var lockAcquired = false
        return try {
            var lockWaitStartMs = System.currentTimeMillis()
            while (!execMutex.tryLock()) {
                val curCellState = _notebook.value.cells.firstOrNull { it.cellId == cellId }?.state
                val curConn = _runtimeState.value as? RuntimeSessionState.Connected
                if (myEpoch != executionEpoch.get() ||
                    myConnEpoch != runtimeSessionEpoch.get() ||
                    curConn == null ||
                    curConn.runtime.runtimeId != targetRuntimeId ||
                    curCellState != CellExecState.QUEUED
                ) {
                    updateCellInternal(cellId) {
                        if (it.state == CellExecState.QUEUED) {
                            it.copy(state = CellExecState.IDLE, executionStartedAtMs = null, activeEditor = null)
                        } else it
                    }
                    return Result.failure(
                        CancellationException(
                            if (curConn == null) "VM disconnected while cell was queued" else "Cell execution cancelled while queued"
                        )
                    )
                }

                // Recover immediately if execMutex is held by a stale coroutine from a previous VM or dead job
                val holderJob = activeExecutionJob.get()
                val holderConnEpoch = activeExecutionSessionEpoch.get()
                val staleVmHolder = holderConnEpoch != -1L && holderConnEpoch != myConnEpoch
                val deadHolder = holderJob == null || !holderJob.isActive
                val waitedMs = System.currentTimeMillis() - lockWaitStartMs
                if (staleVmHolder || (deadHolder && waitedMs > 500L)) {
                    abortAllPendingExecutions("Cleared stalled execution lock from previous VM", markRunningAsError = false)
                    lockWaitStartMs = System.currentTimeMillis()
                } else if (waitedMs > 15_000L && msgIdToDeferred.isEmpty() && activeExecutionCellId.get() == null) {
                    abortAllPendingExecutions("Cleared orphaned execution lock", markRunningAsError = false)
                    lockWaitStartMs = System.currentTimeMillis()
                }
                delay(120L)
            }
            lockAcquired = true
            if (callerJob != null) {
                queuedCellJobs.remove(cellId, callerJob)
            }

            // Re-check inside mutex in case execution was stopped or VM switched while queued
            val latestCell = _notebook.value.cells.firstOrNull { it.cellId == cellId }
            val stillConnected = _runtimeState.value as? RuntimeSessionState.Connected
            if (latestCell == null) {
                return Result.failure(NoSuchElementException("Cell $cellId not found"))
            }
            if (myEpoch != executionEpoch.get() ||
                myConnEpoch != runtimeSessionEpoch.get() ||
                latestCell.state != CellExecState.QUEUED ||
                stillConnected == null ||
                stillConnected.runtime.runtimeId != targetRuntimeId
            ) {
                updateCellInternal(cellId) {
                    if (it.state == CellExecState.QUEUED) {
                        it.copy(state = CellExecState.IDLE, executionStartedAtMs = null, activeEditor = null)
                    } else it
                }
                return Result.failure(
                    CancellationException(
                        if (stillConnected == null) "VM disconnected while cell was queued" else "Cell execution cancelled while queued"
                    )
                )
            }

            activeExecutionJob.set(callerJob)
            activeExecutionSessionEpoch.set(myConnEpoch)
            activeExecutionCellId.set(cellId)

            val start = System.currentTimeMillis()
            val msgId = UUID.randomUUID().toString()
            val deferred = CompletableDeferred<CellExecutionResult>()
            msgIdToCellId[msgId] = cellId
            msgIdToDeferred[msgId] = deferred
            msgIdStartTime[msgId] = start
            lastKernelActivityAtMs[msgId] = start

            updateCellInternal(cellId) {
                it.copy(
                    state = CellExecState.RUNNING,
                    outputs = emptyList(),
                    executionStartedAtMs = start
                )
            }
            emitEvent(actor, "${actorLabel(actor)} running cell", cellId)

            val watchdogJob = scope.launch {
                while (!deferred.isCompleted) {
                    delay(12_000L)
                    if (deferred.isCompleted) break
                    val curConn = _runtimeState.value as? RuntimeSessionState.Connected
                    if (curConn == null ||
                        curConn.runtime.runtimeId != targetRuntimeId ||
                        myConnEpoch != runtimeSessionEpoch.get() ||
                        myEpoch != executionEpoch.get()
                    ) {
                        abortAllPendingExecutions("Colab VM session ended")
                        break
                    }
                    val lastActivity = lastKernelActivityAtMs[msgId] ?: start
                    val silentMs = System.currentTimeMillis() - lastActivity
                    if (silentMs > 20_000L && (!jupyterClient.isKernelConnected() || silentMs > 30_000L)) {
                        val kState = jupyterClient.getKernelExecutionState(kernelId)
                        if (kState == "idle") {
                            delay(1200L)
                            if (!deferred.isCompleted && jupyterClient.getKernelExecutionState(kernelId) == "idle") {
                                completeCellExecution(msgId, cellId)
                                break
                            }
                        } else if (kState == null) {
                            if (confirmRuntimeEndedOnServer(curConn.runtime.runtimeId)) {
                                cleanupLocalRuntimeSession("Colab VM ended on server")
                                _runtimeState.value = RuntimeSessionState.Disconnected
                                emitEvent(ActorSource.USER_GUI, "Colab VM ended — disconnected")
                                break
                            }
                        }
                    }
                }
            }

            try {
                runCatching {
                    jupyterClient.ensureKernelConnected(kernelId)
                    ensureKernelOutputTeeInstalled(kernelId)
                    startCellLogCaptureOnKernel(cellId)
                    lastKernelExecOrPulseAtMs = System.currentTimeMillis()
                    jupyterClient.sendExecuteRequest(latestCell.source, msgId)
                    if (timeoutSec != null && timeoutSec > 0) {
                        withTimeout(timeoutSec * 1000L) {
                            deferred.await()
                        }
                    } else {
                        // Indefinite execution: cell runs for hours until finished or explicitly stopped
                        deferred.await()
                    }
                }.onFailure { err ->
                    msgIdToCellId.remove(msgId)
                    msgIdToDeferred.remove(msgId)
                    msgIdStartTime.remove(msgId)
                    lastKernelActivityAtMs.remove(msgId)
                    val failDuration = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                    val stillQueuedOrRunning = _notebook.value.cells.firstOrNull { it.cellId == cellId }?.state
                    if (stillQueuedOrRunning == CellExecState.RUNNING || stillQueuedOrRunning == CellExecState.QUEUED) {
                        updateCellInternal(cellId) {
                            it.copy(
                                state = CellExecState.ERROR,
                                activeEditor = null,
                                executionStartedAtMs = null,
                                lastExecutionDurationMs = failDuration,
                                outputs = it.outputs + CellOutput.ErrorOutput(
                                    ename = if (err is CancellationException) "Interrupted" else (err::class.simpleName ?: "ExecutionError"),
                                    evalue = err.message ?: "Execution failed",
                                    traceback = emptyList()
                                )
                            )
                        }
                    }
                }
            } finally {
                watchdogJob.cancel()
                msgIdToCellId.remove(msgId)
                msgIdToDeferred.remove(msgId)
                msgIdStartTime.remove(msgId)
                lastKernelActivityAtMs.remove(msgId)
            }
        } finally {
            if (callerJob != null) {
                queuedCellJobs.remove(cellId, callerJob)
            }
            if (lockAcquired) {
                activeExecutionJob.compareAndSet(callerJob, null)
                activeExecutionCellId.compareAndSet(cellId, null)
                execMutex.unlock()
            }
        }
    }

    suspend fun runAllCells(actor: ActorSource = ActorSource.USER_GUI): Result<List<CellExecutionResult>> {
        val codeCells = _notebook.value.cells.filter { it.type == CellType.CODE }
        val startEpoch = executionEpoch.get()
        val results = mutableListOf<CellExecutionResult>()
        for (cell in codeCells) {
            if (executionEpoch.get() != startEpoch || _runtimeState.value !is RuntimeSessionState.Connected) {
                break
            }
            val res = runCell(cell.cellId, actor = actor)
            if (res.isFailure) return Result.failure(res.exceptionOrNull()!!)
            val execRes = res.getOrThrow()
            results += execRes
            if (execRes.state == CellExecState.ERROR) break
        }
        return Result.success(results)
    }

    suspend fun interruptKernel(actor: ActorSource = ActorSource.USER_GUI): Result<Unit> {
        // 1. Immediately cancel any QUEUED cells and any active runAll loop
        executionEpoch.incrementAndGet()
        val stopQueuedErr = CancellationException("Execution stopped by ${actorLabel(actor)}")
        val queuedSnapshot = queuedCellJobs.values.toList()
        queuedCellJobs.clear()
        queuedSnapshot.forEach { it.cancel(stopQueuedErr) }
        var cancelledQueued = false
        _notebook.update { doc ->
            val updated = doc.cells.map { cell ->
                if (cell.state == CellExecState.QUEUED) {
                    cancelledQueued = true
                    cell.copy(
                        state = CellExecState.IDLE,
                        activeEditor = null,
                        executionStartedAtMs = null,
                        activeInputPrompt = null,
                        isInputPassword = false
                    )
                } else cell
            }
            if (cancelledQueued) doc.copy(cells = updated) else doc
        }
        if (cancelledQueued) {
            scope.launch { persistCurrentNotebook() }
        }

        val connectedRuntime = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime
        val kernelId = connectedRuntime?.kernelId
        if (kernelId.isNullOrBlank()) {
            abortAllPendingExecutions("No active kernel connected", markRunningAsError = true)
            return if (cancelledQueued) {
                emitEvent(actor, "${actorLabel(actor)} cancelled queued cells")
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("No active kernel"))
            }
        }

        emitEvent(actor, "${actorLabel(actor)} stopping execution (SIGINT)...")
        val activeEntries = msgIdToDeferred.entries.toList()
        val interruptRes = jupyterClient.interruptKernel(kernelId)

        if (activeEntries.isNotEmpty()) {
            withTimeoutOrNull(2500L) {
                while (activeEntries.any { !it.value.isCompleted }) {
                    delay(150L)
                }
            }
        }

        val lingering = activeEntries.filter { !it.value.isCompleted }
        if (lingering.isEmpty()) {
            // Also clear any orphaned RUNNING cells not backed by an active waiter
            val realState = if (_notebook.value.cells.any { it.state == CellExecState.RUNNING }) {
                jupyterClient.getKernelExecutionState(kernelId)
            } else null
            if (realState != "busy") {
                abortAllPendingExecutions("Execution stopped by ${actorLabel(actor)}", markRunningAsError = false)
            }
            return interruptRes
        }

        var realKernelState = jupyterClient.getKernelExecutionState(kernelId)
        if (realKernelState == "busy") {
            // Send a second SIGINT in case first arrived during an uninterruptible step
            jupyterClient.interruptKernel(kernelId)
            withTimeoutOrNull(1800L) {
                while (lingering.any { !it.value.isCompleted }) {
                    delay(150L)
                }
            }
            if (lingering.any { !it.value.isCompleted }) {
                realKernelState = jupyterClient.getKernelExecutionState(kernelId)
            }
        }

        return when (realKernelState) {
            "idle" -> {
                abortAllPendingExecutions("Execution stopped (kernel is idle)", markRunningAsError = true)
                emitEvent(actor, "Execution stopped")
                Result.success(Unit)
            }
            "busy" -> {
                val msg = "Kernel is still busy on VM (native/pip call ignored SIGINT). Tap Restart Kernel to force-stop."
                emitEvent(actor, msg)
                Result.failure(IllegalStateException(msg))
            }
            else -> {
                val rtCheck = colabControlApi.getRuntime(connectedRuntime.runtimeId)
                val errTxt = rtCheck.exceptionOrNull()?.message?.lowercase().orEmpty()
                if (rtCheck.isFailure && (errTxt.contains("404") || errTxt.contains("410") || errTxt.contains("not_found") || errTxt.contains("not found"))) {
                    outputTeeInstalledKernelId = null
                    jupyterClient.disconnect()
                    _runtimeState.value = RuntimeSessionState.Disconnected
                    abortAllPendingExecutions("Colab VM ended on server", markRunningAsError = true)
                    Result.failure(IllegalStateException("Colab VM ended on server"))
                } else {
                    abortAllPendingExecutions("Execution stopped (kernel unreachable)", markRunningAsError = true)
                    interruptRes
                }
            }
        }
    }

    suspend fun restartKernel(actor: ActorSource = ActorSource.USER_GUI): Result<Unit> {
        val kernelId = (_runtimeState.value as? RuntimeSessionState.Connected)?.runtime?.kernelId
            ?: return Result.failure(IllegalStateException("No active kernel"))
        abortAllPendingExecutions("Kernel restarted by ${actorLabel(actor)}", markRunningAsError = true)
        outputTeeInstalledKernelId = null
        widgetTracker.clear()
        emitEvent(actor, "${actorLabel(actor)} restarted kernel")
        return jupyterClient.restartKernel(kernelId)
    }

    suspend fun refreshCellOutput(cellId: String, actor: ActorSource = ActorSource.USER_GUI): Result<String> {
        val cell = _notebook.value.cells.firstOrNull { it.cellId == cellId }
            ?: return Result.failure(NoSuchElementException("Cell $cellId not found"))

        val connected = _runtimeState.value as? RuntimeSessionState.Connected
        if (connected == null || connected.runtime.kernelId.isNullOrBlank()) {
            if (cell.state == CellExecState.RUNNING || cell.state == CellExecState.QUEUED) {
                abortAllPendingExecutions("Colab VM is not connected", markRunningAsError = true)
            }
            return Result.failure(IllegalStateException("Connect to a Colab VM to refresh cell output"))
        }
        val kernelId = connected.runtime.kernelId

        _refreshingCellIds.update { it + cellId }
        return try {
            runCatching { jupyterClient.ensureKernelConnected(kernelId) }
            val vmKernelState = jupyterClient.getKernelExecutionState(kernelId)
            if (vmKernelState == null) {
                val rtRes = colabControlApi.getRuntime(connected.runtime.runtimeId)
                val msg = rtRes.exceptionOrNull()?.message?.lowercase().orEmpty()
                if (rtRes.isFailure && (msg.contains("404") || msg.contains("410") || msg.contains("not_found") || msg.contains("not found"))) {
                    outputTeeInstalledKernelId = null
                    jupyterClient.disconnect()
                    _runtimeState.value = RuntimeSessionState.Disconnected
                    abortAllPendingExecutions("Colab VM ended on server", markRunningAsError = true)
                    return Result.failure(IllegalStateException("Colab VM ended on server"))
                }
            } else {
                updateKernelStatus(vmKernelState)
            }

            val safeId = cellId.replace(Regex("""[^A-Za-z0-9_.-]"""), "_")
            val fetchCmd = """python3 -c "import base64,json,os; p='/tmp/colab_mcp_logs/$safeId'; d={k:base64.b64encode(open(f'{p}.{k}.log','rb').read()[-131072:]).decode('ascii') for k in ('stdout','stderr') if os.path.exists(f'{p}.{k}.log')}; (not d and os.path.exists(p+'.log')) and d.__setitem__('stdout',base64.b64encode(open(p+'.log','rb').read()[-131072:]).decode('ascii')); print('__CMCP_B64__'+json.dumps(d))" 2>/dev/null || true"""
            val logRes = jupyterClient.runTerminalCommand(fetchCmd)
            val rawOut = logRes.getOrNull().orEmpty()
            var recoveredStdout = ""
            var recoveredStderr = ""
            val b64Idx = rawOut.indexOf("__CMCP_B64__")
            if (b64Idx >= 0) {
                val jsonPart = rawOut.substring(b64Idx + "__CMCP_B64__".length).lineSequence().firstOrNull().orEmpty().trim()
                runCatching {
                    val obj = JSONObject(jsonPart)
                    obj.optString("stdout").takeIf { it.isNotEmpty() }?.let { b64 ->
                        recoveredStdout = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                    }
                    obj.optString("stderr").takeIf { it.isNotEmpty() }?.let { b64 ->
                        recoveredStderr = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                    }
                }
            }

            var recoveredNewText = false
            if (recoveredStdout.isNotEmpty() || recoveredStderr.isNotEmpty()) {
                val mergedStdout = if (recoveredStdout.isNotEmpty()) mergeJupyterStreamText("", recoveredStdout) else ""
                val mergedStderr = if (recoveredStderr.isNotEmpty()) mergeJupyterStreamText("", recoveredStderr) else ""
                updateCellInternal(cellId) { cur ->
                    val nonStream = cur.outputs.filterNot { it is CellOutput.Stream }
                    val existingStdout = cur.outputs.filterIsInstance<CellOutput.Stream>()
                        .filter { it.name == "stdout" }
                        .joinToString("") { it.text }
                    val existingStderr = cur.outputs.filterIsInstance<CellOutput.Stream>()
                        .filter { it.name == "stderr" }
                        .joinToString("") { it.text }

                    val finalStdout = if (mergedStdout.isNotEmpty()) mergedStdout else existingStdout
                    val finalStderr = if (mergedStderr.isNotEmpty()) mergedStderr else existingStderr

                    if (finalStdout != existingStdout || finalStderr != existingStderr) {
                        recoveredNewText = true
                        val rebuiltStreams = buildList {
                            if (finalStdout.isNotEmpty()) add(CellOutput.Stream(name = "stdout", text = finalStdout))
                            if (finalStderr.isNotEmpty()) add(CellOutput.Stream(name = "stderr", text = finalStderr))
                        }
                        cur.copy(outputs = rebuiltStreams + nonStream)
                    } else {
                        cur
                    }
                }
            }

            if (vmKernelState == "idle") {
                val activeMsgIds = msgIdToCellId.entries
                    .filter { it.value == cellId }
                    .map { it.key }
                if (activeMsgIds.isNotEmpty()) {
                    activeMsgIds.forEach { mId -> completeCellExecution(mId, cellId) }
                } else {
                    updateCellInternal(cellId) { cur ->
                        if (cur.state == CellExecState.RUNNING || cur.state == CellExecState.QUEUED) {
                            val dur = cur.executionStartedAtMs?.let { (System.currentTimeMillis() - it).coerceAtLeast(1L) }
                            cur.copy(
                                state = CellExecState.IDLE,
                                executionStartedAtMs = null,
                                lastExecutionDurationMs = dur ?: cur.lastExecutionDurationMs,
                                activeInputPrompt = null,
                                isInputPassword = false
                            )
                        } else cur
                    }
                }
            }

            scope.launch { persistCurrentNotebook() }
            val summary = when {
                recoveredNewText -> "Recovered missed output from VM (${vmKernelState ?: "connected"})"
                vmKernelState == "busy" -> "Refreshed — cell is still running on VM"
                vmKernelState == "idle" -> "Output synced — kernel is idle"
                else -> "Checked VM status — unable to reach kernel"
            }
            emitEvent(actor, summary, cellId)
            Result.success(summary)
        } finally {
            _refreshingCellIds.update { it - cellId }
        }
    }

    private fun ensureKernelOutputTeeInstalled(kernelId: String) {
        if (outputTeeInstalledKernelId == kernelId) return
        val setupPy = """
import os, re, sys
_cmcp_dir = '/tmp/colab_mcp_logs'
os.makedirs(_cmcp_dir, exist_ok=True)
_cmcp_fps = {}
class _ColabMcpTee:
    _cmcp_wrapped = True
    def __init__(self, orig, stream_name):
        self._orig = orig
        self._stream_name = stream_name
    def write(self, data):
        fp = _cmcp_fps.get(self._stream_name)
        if fp is not None and data:
            try:
                fp.write(data)
                fp.flush()
            except Exception:
                pass
        return self._orig.write(data)
    def flush(self):
        fp = _cmcp_fps.get(self._stream_name)
        if fp is not None:
            try:
                fp.flush()
            except Exception:
                pass
        return self._orig.flush()
    def __getattr__(self, name):
        return getattr(self._orig, name)
if not getattr(sys.stdout, '_cmcp_wrapped', False):
    sys.stdout = _ColabMcpTee(sys.stdout, 'stdout')
if not getattr(sys.stderr, '_cmcp_wrapped', False):
    sys.stderr = _ColabMcpTee(sys.stderr, 'stderr')
def __cmcp_end(*args, **kwargs):
    for k in list(_cmcp_fps.keys()):
        fp = _cmcp_fps.pop(k, None)
        if fp is not None:
            try:
                fp.flush()
                fp.close()
            except Exception:
                pass
def __cmcp_start(cid):
    __cmcp_end()
    safe = re.sub(r'[^A-Za-z0-9_.-]', '_', str(cid))
    for k in ('stdout', 'stderr'):
        try:
            _cmcp_fps[k] = open(os.path.join(_cmcp_dir, f'{safe}.{k}.log'), 'w', encoding='utf-8', errors='replace')
        except Exception:
            pass
try:
    _ip = get_ipython()
    if _ip is not None and not getattr(_ip, '_cmcp_hooked', False):
        _ip.events.register('post_run_cell', __cmcp_end)
        _ip._cmcp_hooked = True
except Exception:
    pass
        """.trimIndent()
        if (jupyterClient.sendSilentExecuteRequest(setupPy)) {
            outputTeeInstalledKernelId = kernelId
        }
    }

    private fun startCellLogCaptureOnKernel(cellId: String) {
        val safeId = cellId.replace(Regex("""[^A-Za-z0-9_.-]"""), "_")
        val startSnippet = "if '__cmcp_start' in globals(): __cmcp_start('$safeId')"
        jupyterClient.sendSilentExecuteRequest(startSnippet)
    }

    fun sendCellInput(cellId: String, input: String): Boolean {
        updateCellInternal(cellId) { it.copy(activeInputPrompt = null, isInputPassword = false) }
        val ok = jupyterClient.sendInputReply(input)
        if (ok) {
            emitEvent(ActorSource.USER_GUI, "Submitted input to cell")
        } else {
            emitEvent(ActorSource.USER_GUI, "Failed to send input: kernel socket not ready")
        }
        return ok
    }

    suspend fun mountGoogleDrive(actor: ActorSource = ActorSource.USER_GUI): Result<String> {
        if (_runtimeState.value !is RuntimeSessionState.Connected) {
            return Result.failure(IllegalStateException("No Colab runtime connected. Connect to a runtime first."))
        }

        emitEvent(actor, "Preparing OAuth Google Drive credentials...")
        val tokenInfo = authRepository.getDriveMountTokenInfo(forceRefresh = false, accountId = accountId)
            ?: return Result.failure(
                IllegalStateException("Google OAuth credentials expired or unavailable. Refresh sign-in first.")
            )
        if (!tokenInfo.hasDriveScope) {
            return Result.failure(
                IllegalStateException("Current Google token lacks Drive permissions. Re-sign in to grant Google Drive access.")
            )
        }

        val pushRes = pushDriveCredentialsToVm(tokenInfo)
        if (pushRes.isFailure) {
            val err = pushRes.exceptionOrNull()
            return Result.failure(
                IllegalStateException("Unable to configure Drive credentials on VM: ${err?.message ?: "Terminal error"}", err)
            )
        }

        val driveMountCode = buildDriveMountPythonScript()
        val currentCells = _notebook.value.cells
        val existingCell = currentCells.firstOrNull { cell ->
            cell.source.contains("Colab MCP Google Drive OAuth Mount") ||
                cell.source.contains("# Mount Google Drive to /content/drive")
        }
        val targetCellId = if (existingCell != null) {
            if (existingCell.source.trim() != driveMountCode.trim()) {
                updateCell(existingCell.cellId, driveMountCode, actor)
            }
            existingCell.cellId
        } else {
            createCell(index = 0, type = CellType.CODE, source = driveMountCode, actor = actor).cellId
        }

        emitEvent(actor, "Mounting Google Drive at /content/drive/MyDrive...")
        val execResult = runCell(targetCellId, actor = actor)
        val cellSucceeded = execResult.getOrNull()?.state != CellExecState.ERROR

        if (cellSucceeded) {
            isDriveBridgeActive = true
            scheduleDriveTokenRenewal(tokenInfo.expiresAtMs)
            scope.launch {
                delay(1200L)
                listFiles(_currentDirectory.value, actor)
            }
            return Result.success("Google Drive mounted at /content/drive/MyDrive")
        }

        val errMsg = execResult.getOrNull()?.outputs
            ?.filterIsInstance<CellOutput.ErrorOutput>()
            ?.firstOrNull()
            ?.let { "${it.ename}: ${it.evalue}" }
            ?: execResult.exceptionOrNull()?.message
            ?: "Google Drive mount failed"
        return Result.failure(IllegalStateException(errMsg))
    }

    private suspend fun pushDriveCredentialsToVm(
        tokenInfo: com.jua.colab.data.auth.DriveTokenInfo
    ): Result<String> {
        val tokenStateJson = JSONObject().apply {
            put("access_token", tokenInfo.accessToken)
            put("token_type", "Bearer")
            put("expires_at_ms", tokenInfo.expiresAtMs)
        }.toString()

        val driveFsPy = """
import ctypes.util
import datetime
import errno
import glob
import json
import os
import stat
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

if not os.environ.get("FUSE_LIBRARY_NAME") and not ctypes.util.find_library("fuse") and not ctypes.util.find_library("fuse3"):
    for _cand in (
        glob.glob("/lib/*/libfuse.so.2*")
        + glob.glob("/usr/lib/*/libfuse.so.2*")
        + glob.glob("/lib/*/libfuse3.so.3*")
        + glob.glob("/usr/lib/*/libfuse3.so.3*")
    ):
        os.environ["FUSE_LIBRARY_NAME"] = _cand
        break

import mfusepy as fuse

TOKEN_PATH = "/root/.config/colab_drive/.drive_token.json"
STAGE_DIR = "/tmp/colab_drive_stage"
DRIVE_API = "https://www.googleapis.com/drive/v3"
DRIVE_UPLOAD_API = "https://www.googleapis.com/upload/drive/v3"
FOLDER_MIME = "application/vnd.google-apps.folder"
SHORTCUT_MIME = "application/vnd.google-apps.shortcut"
GDOC_PREFIX = "application/vnd.google-apps."
DIR_CACHE_TTL_SEC = 30.0
READ_CHUNK_BYTES = 1024 * 1024
UPLOAD_CHUNK_BYTES = 4 * 1024 * 1024


def _parse_time_ns(iso_str):
    if not iso_str:
        return int(time.time() * 1_000_000_000)
    try:
        dt = datetime.datetime.fromisoformat(iso_str.replace("Z", "+00:00"))
        return int(dt.timestamp() * 1_000_000_000)
    except Exception:
        return int(time.time() * 1_000_000_000)


class _OpenHandle:
    def __init__(self, fh, path, file_id, parent_id, meta, writable):
        self.fh = fh
        self.path = path
        self.file_id = file_id
        self.parent_id = parent_id
        self.meta = meta
        self.writable = writable
        self.lock = threading.Lock()
        self.buf_start = -1
        self.buf_data = b""
        self.tmp_path = None
        self.fd = -1
        self.dirty = False
        self.size = int(meta.get("size", 0))
        self.mtime_ns = int(meta.get("mtime_ns", int(time.time() * 1_000_000_000)))


class GoogleDriveFS(fuse.Operations):
    use_ns = True

    def __init__(self):
        os.makedirs(STAGE_DIR, exist_ok=True)
        self._lock = threading.RLock()
        self._dir_cache = {}
        self._created_overlay = {}
        self._deleted_overlay = {}
        self._quota_cache = (0.0, 15 * 1024**3, 100 * 1024**3)
        self._token_mtime = -1.0
        self._cached_token = ""
        self._next_fh = 10
        self._handles = {}
        self._open_paths = {}

    def _get_token(self, force_reload=False):
        with self._lock:
            st = os.stat(TOKEN_PATH)
            if force_reload or st.st_mtime != self._token_mtime or not self._cached_token:
                with open(TOKEN_PATH, "r", encoding="utf-8") as f:
                    data = json.load(f)
                self._cached_token = data["access_token"]
                self._token_mtime = st.st_mtime
            return self._cached_token

    def _request(self, url, method="GET", body=None, headers=None, timeout=60):
        last_err = None
        reloaded_after_401 = False
        for attempt in range(4):
            tok = self._get_token(force_reload=reloaded_after_401)
            req_headers = {
                "Authorization": f"Bearer {tok}",
                "User-Agent": "colab-mcp-drive/1.0",
            }
            if headers:
                req_headers.update(headers)
            data_bytes = body.encode("utf-8") if isinstance(body, str) else body
            req = urllib.request.Request(url, data=data_bytes, headers=req_headers, method=method)
            try:
                resp = urllib.request.urlopen(req, timeout=timeout)
                return resp.status, dict(resp.headers.items()), resp.read()
            except urllib.error.HTTPError as exc:
                err_body = exc.read()
                if exc.code == 401 and not reloaded_after_401:
                    reloaded_after_401 = True
                    continue
                if exc.code in (429, 500, 502, 503) and attempt < 3:
                    time.sleep(0.5 * (2 ** attempt))
                    last_err = exc
                    continue
                if exc.code == 404:
                    raise fuse.FuseOSError(errno.ENOENT)
                if exc.code == 403:
                    msg = err_body.decode("utf-8", errors="replace").lower()
                    if ("ratelimit" in msg or "userratelimit" in msg) and attempt < 3:
                        time.sleep(0.8 * (2 ** attempt))
                        last_err = exc
                        continue
                    raise fuse.FuseOSError(errno.EACCES)
                if exc.code == 416:
                    return 416, {}, b""
                raise fuse.FuseOSError(errno.EIO)
            except fuse.FuseOSError:
                raise
            except Exception as exc:
                last_err = exc
                if attempt < 3:
                    time.sleep(0.4 * (2 ** attempt))
                    continue
                raise fuse.FuseOSError(errno.EIO)
        raise fuse.FuseOSError(errno.EIO)

    def _invalidate_dir(self, folder_id):
        with self._lock:
            self._dir_cache.pop(folder_id, None)

    def _overlay_add(self, parent_id, meta):
        now = time.monotonic()
        with self._lock:
            c_map = self._created_overlay.setdefault(parent_id, {})
            c_map[meta["name"]] = (now + 10.0, meta)
            d_map = self._deleted_overlay.get(parent_id)
            if d_map:
                d_map.pop(meta["name"], None)
            cached = self._dir_cache.get(parent_id)
            if cached is not None:
                cached[1][meta["name"]] = meta

    def _overlay_remove(self, parent_id, name):
        now = time.monotonic()
        with self._lock:
            d_map = self._deleted_overlay.setdefault(parent_id, {})
            d_map[name] = now + 10.0
            c_map = self._created_overlay.get(parent_id)
            if c_map:
                c_map.pop(name, None)
            cached = self._dir_cache.get(parent_id)
            if cached is not None:
                cached[1].pop(name, None)

    def _apply_overlays_locked(self, folder_id, children, now):
        d_map = self._deleted_overlay.get(folder_id)
        if d_map:
            expired = [k for k, exp in d_map.items() if exp <= now]
            for k in expired:
                d_map.pop(k, None)
            for k in d_map:
                children.pop(k, None)
        c_map = self._created_overlay.get(folder_id)
        if c_map:
            expired = [k for k, (exp, _) in c_map.items() if exp <= now]
            for k in expired:
                c_map.pop(k, None)
            for k, (_, meta) in c_map.items():
                if k not in children:
                    children[k] = meta

    def _list_folder(self, folder_id, force=False):
        now = time.monotonic()
        with self._lock:
            cached = self._dir_cache.get(folder_id)
            if not force and cached is not None and cached[0] > now:
                out = dict(cached[1])
                self._apply_overlays_locked(folder_id, out, now)
                return out

        children = {}
        page_token = None
        while True:
            params = {
                "q": f"'{folder_id}' in parents and trashed = false",
                "fields": "nextPageToken,files(id,name,mimeType,size,modifiedTime,createdTime,shortcutDetails)",
                "pageSize": "1000",
                "supportsAllDrives": "true",
                "includeItemsFromAllDrives": "true",
                "orderBy": "modifiedTime desc",
            }
            if page_token:
                params["pageToken"] = page_token
            url = f"{DRIVE_API}/files?{urllib.parse.urlencode(params)}"
            _, _, raw = self._request(url)
            payload = json.loads(raw.decode("utf-8"))
            for item in payload.get("files", []):
                name = item.get("name", "")
                if not name or "/" in name or "\x00" in name or name in (".", ".."):
                    continue
                if name in children:
                    continue
                mime = item.get("mimeType", "")
                eff_id = item["id"]
                eff_mime = mime
                if mime == SHORTCUT_MIME:
                    sd = item.get("shortcutDetails") or {}
                    if sd.get("targetId"):
                        eff_id = sd["targetId"]
                        eff_mime = sd.get("targetMimeType", mime)
                is_dir = eff_mime == FOLDER_MIME
                is_gdoc = (not is_dir) and eff_mime.startswith(GDOC_PREFIX)
                size_val = 0 if (is_dir or is_gdoc) else int(item.get("size") or 0)
                mtime_ns = _parse_time_ns(item.get("modifiedTime"))
                ctime_ns = _parse_time_ns(item.get("createdTime") or item.get("modifiedTime"))
                children[name] = {
                    "id": eff_id,
                    "raw_id": item["id"],
                    "parent_id": folder_id,
                    "name": name,
                    "mime": eff_mime,
                    "is_dir": is_dir,
                    "is_gdoc": is_gdoc,
                    "size": size_val,
                    "mtime_ns": mtime_ns,
                    "ctime_ns": ctime_ns,
                }
            page_token = payload.get("nextPageToken")
            if not page_token:
                break

        with self._lock:
            now_after = time.monotonic()
            self._apply_overlays_locked(folder_id, children, now_after)
            self._dir_cache[folder_id] = (now_after + DIR_CACHE_TTL_SEC, children)
            return dict(children)

    def _root_meta(self):
        now_ns = int(time.time() * 1_000_000_000)
        return {
            "id": "root",
            "raw_id": "root",
            "parent_id": "root",
            "name": "",
            "mime": FOLDER_MIME,
            "is_dir": True,
            "is_gdoc": False,
            "size": 0,
            "mtime_ns": now_ns,
            "ctime_ns": now_ns,
        }

    def _resolve(self, path):
        norm = os.path.normpath(path)
        if norm == "/":
            return self._root_meta()
        parts = [p for p in norm.split("/") if p]
        cur_id = "root"
        meta = None
        for idx, part in enumerate(parts):
            children = self._list_folder(cur_id)
            meta = children.get(part)
            if meta is None:
                raise fuse.FuseOSError(errno.ENOENT)
            if idx < len(parts) - 1:
                if not meta["is_dir"]:
                    raise fuse.FuseOSError(errno.ENOTDIR)
                cur_id = meta["id"]
        return meta

    def _resolve_parent(self, path):
        norm = os.path.normpath(path)
        if norm == "/":
            raise fuse.FuseOSError(errno.EINVAL)
        parent_path, name = os.path.split(norm)
        if not name or name in (".", ".."):
            raise fuse.FuseOSError(errno.EINVAL)
        parent_meta = self._resolve(parent_path or "/")
        if not parent_meta["is_dir"]:
            raise fuse.FuseOSError(errno.ENOTDIR)
        return parent_meta, name

    @fuse.overrides(fuse.Operations)
    def getattr(self, path, fh=None):
        norm = os.path.normpath(path)
        meta = self._resolve(norm)
        size = meta["size"]
        mtime_ns = meta["mtime_ns"]
        with self._lock:
            active_h = self._handles.get(fh) if fh is not None else None
            if active_h is None:
                active_h = self._open_paths.get(norm)
            if active_h is not None and active_h.writable:
                size = active_h.size
                mtime_ns = active_h.mtime_ns
        if meta["is_dir"]:
            return {
                "st_mode": stat.S_IFDIR | 0o755,
                "st_nlink": 2,
                "st_size": 4096,
                "st_ctime": meta["ctime_ns"],
                "st_mtime": mtime_ns,
                "st_atime": mtime_ns,
                "st_uid": 0,
                "st_gid": 0,
            }
        perms = 0o444 if meta["is_gdoc"] else 0o644
        return {
            "st_mode": stat.S_IFREG | perms,
            "st_nlink": 1,
            "st_size": size,
            "st_ctime": meta["ctime_ns"],
            "st_mtime": mtime_ns,
            "st_atime": mtime_ns,
            "st_uid": 0,
            "st_gid": 0,
        }

    @fuse.overrides(fuse.Operations)
    def readdir(self, path, fh):
        meta = self._resolve(path)
        if not meta["is_dir"]:
            raise fuse.FuseOSError(errno.ENOTDIR)
        children = self._list_folder(meta["id"])
        return [".", ".."] + list(children.keys())

    @fuse.overrides(fuse.Operations)
    def statfs(self, path):
        now = time.monotonic()
        with self._lock:
            exp, used_b, total_b = self._quota_cache
        if now >= exp:
            try:
                _, _, raw = self._request(f"{DRIVE_API}/about?fields=storageQuota")
                q = json.loads(raw.decode("utf-8")).get("storageQuota", {})
                limit_b = int(q.get("limit") or 100 * 1024**3)
                usage_b = int(q.get("usage") or 0)
                total_b = max(limit_b, usage_b + 1024**3)
                used_b = usage_b
            except Exception:
                pass
            with self._lock:
                self._quota_cache = (time.monotonic() + 120.0, used_b, total_b)
        bsize = 4096
        blocks = max(1, total_b // bsize)
        avail = max(0, (total_b - used_b) // bsize)
        return {
            "f_bsize": bsize,
            "f_frsize": bsize,
            "f_blocks": blocks,
            "f_bfree": avail,
            "f_bavail": avail,
            "f_files": 1000000,
            "f_ffree": 900000,
            "f_namemax": 255,
        }

    def _download_to_fd(self, file_id, fd, total_size):
        pos = 0
        while pos < total_size:
            end = min(total_size - 1, pos + UPLOAD_CHUNK_BYTES - 1)
            status, _, chunk = self._request(
                f"{DRIVE_API}/files/{file_id}?alt=media&supportsAllDrives=true",
                headers={"Range": f"bytes={pos}-{end}"},
                timeout=120,
            )
            if status == 200:
                os.lseek(fd, 0, os.SEEK_SET)
                os.write(fd, chunk)
                return
            if not chunk:
                break
            os.lseek(fd, pos, os.SEEK_SET)
            os.write(fd, chunk)
            pos += len(chunk)

    def _alloc_writable_handle(self, norm_path, meta, populate_existing, mark_dirty):
        tf = tempfile.NamedTemporaryFile(dir=STAGE_DIR, prefix="cdrv_", delete=False)
        tmp_path = tf.name
        fd = tf.fileno()
        try:
            if populate_existing and meta["size"] > 0 and not meta["is_gdoc"]:
                self._download_to_fd(meta["id"], fd, meta["size"])
            with self._lock:
                fh = self._next_fh
                self._next_fh += 1
                h = _OpenHandle(
                    fh=fh,
                    path=norm_path,
                    file_id=meta["id"],
                    parent_id=meta["parent_id"],
                    meta=meta,
                    writable=True,
                )
                h.tmp_path = tmp_path
                h.fd = fd
                h.dirty = mark_dirty
                if mark_dirty and not populate_existing:
                    h.size = 0
                self._handles[fh] = h
                self._open_paths[norm_path] = h
                # Keep Python file object alive by detaching ownership cleanly:
                # close wrapper only after duplicating or keep os.fd directly.
                dup_fd = os.dup(fd)
                h.fd = dup_fd
            tf.close()
            return fh
        except Exception:
            try:
                tf.close()
            except Exception:
                pass
            if os.path.exists(tmp_path):
                try:
                    os.unlink(tmp_path)
                except Exception:
                    pass
            raise

    @fuse.overrides(fuse.Operations)
    def open(self, path, flags):
        norm = os.path.normpath(path)
        meta = self._resolve(norm)
        if meta["is_dir"]:
            raise fuse.FuseOSError(errno.EISDIR)
        acc_mode = flags & os.O_ACCMODE
        wants_write = (acc_mode in (os.O_WRONLY, os.O_RDWR)) or bool(flags & os.O_TRUNC) or bool(flags & os.O_APPEND)
        if wants_write and meta["is_gdoc"]:
            raise fuse.FuseOSError(errno.EACCES)
        if wants_write:
            is_trunc = bool(flags & os.O_TRUNC)
            return self._alloc_writable_handle(
                norm_path=norm,
                meta=meta,
                populate_existing=(not is_trunc),
                mark_dirty=is_trunc,
            )
        with self._lock:
            active_w = self._open_paths.get(norm)
        if active_w is not None and active_w.writable and active_w.dirty:
            with active_w.lock:
                self._upload_handle_locked(active_w)
                meta = dict(meta)
                meta["size"] = active_w.size
                meta["mtime_ns"] = active_w.mtime_ns
        with self._lock:
            fh = self._next_fh
            self._next_fh += 1
            h = _OpenHandle(
                fh=fh,
                path=norm,
                file_id=meta["id"],
                parent_id=meta["parent_id"],
                meta=meta,
                writable=False,
            )
            self._handles[fh] = h
            return fh

    @fuse.overrides(fuse.Operations)
    def create(self, path, mode, fi=None):
        norm = os.path.normpath(path)
        parent_meta, name = self._resolve_parent(norm)
        existing = self._list_folder(parent_meta["id"]).get(name)
        if existing is not None:
            if existing["is_dir"]:
                raise fuse.FuseOSError(errno.EISDIR)
            return self._alloc_writable_handle(norm, existing, populate_existing=False, mark_dirty=True)
        body = json.dumps({"name": name, "parents": [parent_meta["id"]]})
        _, _, raw = self._request(
            f"{DRIVE_API}/files?supportsAllDrives=true&fields=id,name,mimeType,size,modifiedTime,createdTime",
            method="POST",
            body=body,
            headers={"Content-Type": "application/json; charset=UTF-8"},
        )
        created = json.loads(raw.decode("utf-8"))
        now_ns = int(time.time() * 1_000_000_000)
        meta = {
            "id": created["id"],
            "raw_id": created["id"],
            "parent_id": parent_meta["id"],
            "name": name,
            "mime": created.get("mimeType", "application/octet-stream"),
            "is_dir": False,
            "is_gdoc": False,
            "size": 0,
            "mtime_ns": now_ns,
            "ctime_ns": now_ns,
        }
        self._overlay_add(parent_meta["id"], meta)
        return self._alloc_writable_handle(norm, meta, populate_existing=False, mark_dirty=True)

    @fuse.overrides(fuse.Operations)
    def read(self, path, size, offset, fh):
        with self._lock:
            h = self._handles.get(fh)
        if h is None:
            raise fuse.FuseOSError(errno.EBADF)
        with h.lock:
            if h.writable:
                return os.pread(h.fd, size, offset)
            if h.meta["is_gdoc"] or size <= 0 or offset >= h.size:
                return b""
            want = min(size, h.size - offset)
            if h.buf_start >= 0 and h.buf_start <= offset and (offset + want) <= (h.buf_start + len(h.buf_data)):
                rel = offset - h.buf_start
                return h.buf_data[rel : rel + want]
            fetch_len = max(want, READ_CHUNK_BYTES)
            end = min(h.size - 1, offset + fetch_len - 1)
            status, _, data = self._request(
                f"{DRIVE_API}/files/{h.file_id}?alt=media&supportsAllDrives=true",
                headers={"Range": f"bytes={offset}-{end}"},
                timeout=120,
            )
            if status == 416:
                return b""
            if status == 200:
                h.buf_start = 0
                h.buf_data = data
                return data[offset : offset + want]
            h.buf_start = offset
            h.buf_data = data
            return data[:want]

    @fuse.overrides(fuse.Operations)
    def write(self, path, buf, offset, fh):
        with self._lock:
            h = self._handles.get(fh)
        if h is None or not h.writable:
            raise fuse.FuseOSError(errno.EBADF)
        with h.lock:
            written = os.pwrite(h.fd, buf, offset)
            h.dirty = True
            h.size = max(h.size, offset + written)
            h.mtime_ns = int(time.time() * 1_000_000_000)
            return written

    @fuse.overrides(fuse.Operations)
    def truncate(self, path, length, fh=None):
        norm = os.path.normpath(path)
        with self._lock:
            h = self._handles.get(fh) if fh is not None else self._open_paths.get(norm)
        if h is not None and h.writable:
            with h.lock:
                os.ftruncate(h.fd, length)
                h.dirty = True
                h.size = length
                h.mtime_ns = int(time.time() * 1_000_000_000)
            return 0
        meta = self._resolve(norm)
        if meta["is_dir"]:
            raise fuse.FuseOSError(errno.EISDIR)
        tmp_fh = self._alloc_writable_handle(norm, meta, populate_existing=(length > 0), mark_dirty=True)
        try:
            with self._lock:
                th = self._handles[tmp_fh]
            with th.lock:
                os.ftruncate(th.fd, length)
                th.size = length
                th.dirty = True
        finally:
            self.release(norm, tmp_fh)
        return 0

    def _upload_handle_locked(self, h):
        if not h.dirty or not h.writable:
            return
        total_size = os.fstat(h.fd).st_size
        if total_size == 0:
            self._request(
                f"{DRIVE_UPLOAD_API}/files/{h.file_id}?uploadType=media&supportsAllDrives=true",
                method="PATCH",
                body=b"",
                headers={
                    "Content-Type": "application/octet-stream",
                    "Content-Length": "0",
                },
                timeout=60,
            )
        else:
            init_headers = {
                "Content-Type": "application/json; charset=UTF-8",
                "X-Upload-Content-Type": "application/octet-stream",
                "X-Upload-Content-Length": str(total_size),
            }
            _, resp_headers, _ = self._request(
                f"{DRIVE_UPLOAD_API}/files/{h.file_id}?uploadType=resumable&supportsAllDrives=true",
                method="PATCH",
                body="{}",
                headers=init_headers,
                timeout=60,
            )
            session_uri = None
            for k, v in resp_headers.items():
                if k.lower() == "location":
                    session_uri = v
                    break
            if not session_uri:
                raise fuse.FuseOSError(errno.EIO)

            pos = 0
            while pos < total_size:
                chunk = os.pread(h.fd, UPLOAD_CHUNK_BYTES, pos)
                if not chunk:
                    break
                self._put_chunk(session_uri, chunk, pos, total_size)
                pos += len(chunk)

        h.dirty = False
        h.size = total_size
        now_ns = int(time.time() * 1_000_000_000)
        h.mtime_ns = now_ns
        updated_meta = dict(h.meta)
        updated_meta["size"] = total_size
        updated_meta["mtime_ns"] = now_ns
        h.meta = updated_meta
        self._overlay_add(h.parent_id, updated_meta)
        self._invalidate_dir(h.parent_id)

    def _put_chunk(self, session_uri, chunk_bytes, start, total_size):
        last_err = None
        force_reload = False
        for attempt in range(4):
            tok = self._get_token(force_reload=force_reload)
            end = start + len(chunk_bytes) - 1
            hdrs = {
                "Authorization": f"Bearer {tok}",
                "Content-Length": str(len(chunk_bytes)),
                "Content-Range": f"bytes {start}-{end}/{total_size}",
                "Content-Type": "application/octet-stream",
            }
            req = urllib.request.Request(session_uri, data=chunk_bytes, headers=hdrs, method="PUT")
            try:
                urllib.request.urlopen(req, timeout=180).read()
                return
            except urllib.error.HTTPError as exc:
                exc.read()
                if exc.code == 308:
                    return
                if exc.code == 401 and attempt < 3:
                    force_reload = True
                    time.sleep(0.2)
                    last_err = exc
                    continue
                if exc.code in (429, 500, 502, 503) and attempt < 3:
                    time.sleep(0.6 * (2 ** attempt))
                    last_err = exc
                    continue
                raise fuse.FuseOSError(errno.EIO)
            except Exception as exc:
                last_err = exc
                if attempt < 3:
                    time.sleep(0.5 * (2 ** attempt))
                    continue
                raise fuse.FuseOSError(errno.EIO)

    @fuse.overrides(fuse.Operations)
    def flush(self, path, fh):
        with self._lock:
            h = self._handles.get(fh)
        if h is not None and h.writable:
            with h.lock:
                self._upload_handle_locked(h)
        return 0

    @fuse.overrides(fuse.Operations)
    def fsync(self, path, datasync, fh):
        return self.flush(path, fh)

    @fuse.overrides(fuse.Operations)
    def release(self, path, fh):
        with self._lock:
            h = self._handles.pop(fh, None)
            if h is not None and self._open_paths.get(h.path) is h:
                self._open_paths.pop(h.path, None)
        if h is None:
            return 0
        if h.writable:
            try:
                with h.lock:
                    self._upload_handle_locked(h)
            finally:
                try:
                    if h.fd >= 0:
                        os.close(h.fd)
                        h.fd = -1
                except Exception:
                    pass
                if h.tmp_path and os.path.exists(h.tmp_path):
                    try:
                        os.unlink(h.tmp_path)
                    except Exception:
                        pass
        return 0

    @fuse.overrides(fuse.Operations)
    def mkdir(self, path, mode):
        parent_meta, name = self._resolve_parent(path)
        body = json.dumps({
            "name": name,
            "mimeType": FOLDER_MIME,
            "parents": [parent_meta["id"]],
        })
        _, _, raw = self._request(
            f"{DRIVE_API}/files?supportsAllDrives=true&fields=id,name,mimeType,modifiedTime,createdTime",
            method="POST",
            body=body,
            headers={"Content-Type": "application/json; charset=UTF-8"},
        )
        created = json.loads(raw.decode("utf-8"))
        now_ns = int(time.time() * 1_000_000_000)
        folder_meta = {
            "id": created["id"],
            "raw_id": created["id"],
            "parent_id": parent_meta["id"],
            "name": name,
            "mime": FOLDER_MIME,
            "is_dir": True,
            "is_gdoc": False,
            "size": 0,
            "mtime_ns": now_ns,
            "ctime_ns": now_ns,
        }
        self._overlay_add(parent_meta["id"], folder_meta)
        return 0

    @fuse.overrides(fuse.Operations)
    def unlink(self, path):
        meta = self._resolve(path)
        if meta["is_dir"]:
            raise fuse.FuseOSError(errno.EISDIR)
        self._request(
            f"{DRIVE_API}/files/{meta['raw_id']}?supportsAllDrives=true",
            method="PATCH",
            body=json.dumps({"trashed": True}),
            headers={"Content-Type": "application/json; charset=UTF-8"},
        )
        self._overlay_remove(meta["parent_id"], meta["name"])
        return 0

    @fuse.overrides(fuse.Operations)
    def rmdir(self, path):
        meta = self._resolve(path)
        if not meta["is_dir"]:
            raise fuse.FuseOSError(errno.ENOTDIR)
        if meta["id"] == "root":
            raise fuse.FuseOSError(errno.EBUSY)
        if self._list_folder(meta["id"], force=True):
            raise fuse.FuseOSError(errno.ENOTEMPTY)
        self._request(
            f"{DRIVE_API}/files/{meta['raw_id']}?supportsAllDrives=true",
            method="PATCH",
            body=json.dumps({"trashed": True}),
            headers={"Content-Type": "application/json; charset=UTF-8"},
        )
        self._overlay_remove(meta["parent_id"], meta["name"])
        self._invalidate_dir(meta["id"])
        return 0

    @fuse.overrides(fuse.Operations)
    def rename(self, old, new):
        old_norm = os.path.normpath(old)
        new_norm = os.path.normpath(new)
        old_meta = self._resolve(old_norm)
        old_parent, old_name = self._resolve_parent(old_norm)
        new_parent, new_name = self._resolve_parent(new_norm)

        existing = self._list_folder(new_parent["id"]).get(new_name)
        if existing is not None and existing["raw_id"] != old_meta["raw_id"]:
            if existing["is_dir"]:
                if self._list_folder(existing["id"], force=True):
                    raise fuse.FuseOSError(errno.ENOTEMPTY)
            self._request(
                f"{DRIVE_API}/files/{existing['raw_id']}?supportsAllDrives=true",
                method="PATCH",
                body=json.dumps({"trashed": True}),
                headers={"Content-Type": "application/json; charset=UTF-8"},
            )
            self._overlay_remove(new_parent["id"], new_name)

        q = {"supportsAllDrives": "true"}
        if old_parent["id"] != new_parent["id"]:
            q["addParents"] = new_parent["id"]
            q["removeParents"] = old_parent["id"]
        self._request(
            f"{DRIVE_API}/files/{old_meta['raw_id']}?{urllib.parse.urlencode(q)}",
            method="PATCH",
            body=json.dumps({"name": new_name}),
            headers={"Content-Type": "application/json; charset=UTF-8"},
        )
        self._overlay_remove(old_parent["id"], old_name)
        moved_meta = dict(old_meta)
        moved_meta["parent_id"] = new_parent["id"]
        moved_meta["name"] = new_name
        self._overlay_add(new_parent["id"], moved_meta)
        with self._lock:
            h = self._open_paths.pop(old_norm, None)
            if h is not None:
                h.path = new_norm
                h.parent_id = new_parent["id"]
                h.meta = moved_meta
                self._open_paths[new_norm] = h
        return 0

    @fuse.overrides(fuse.Operations)
    def chmod(self, path, mode):
        return 0

    @fuse.overrides(fuse.Operations)
    def chown(self, path, uid, gid):
        return 0

    @fuse.overrides(fuse.Operations)
    def utimens(self, path, times=None):
        return 0


if __name__ == "__main__":
    mountpoint = sys.argv[1]
    fuse.FUSE(GoogleDriveFS(), mountpoint, foreground=True, nothreads=False, fsname="GoogleDrive")
""".trimIndent() + "\n"

        val tokenB64 = Base64.encodeToString(tokenStateJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val fsB64 = Base64.encodeToString(driveFsPy.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        val bootstrapPy = """
import base64, os, shutil, subprocess
cfg_dir = "/root/.config/colab_drive"
os.makedirs(cfg_dir, exist_ok=True)
os.chmod(cfg_dir, 0o700)
def write_secret(path, b64_data, mode):
    tmp = path + ".tmp"
    with open(tmp, "wb") as f:
        f.write(base64.b64decode(b64_data))
    os.chmod(tmp, mode)
    os.replace(tmp, path)
write_secret(os.path.join(cfg_dir, ".drive_token.json"), "$tokenB64", 0o600)
write_secret(os.path.join(cfg_dir, "drive_fs.py"), "$fsB64", 0o700)
if shutil.which("pkill"):
    subprocess.run(["pkill", "-f", "drive_token_server.py"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
print("DRIVE_CREDS_OK")
""".trimIndent()

        val bootstrapB64 = Base64.encodeToString(bootstrapPy.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val cmd = "printf '%s' '$bootstrapB64' | base64 -d | python3"
        val res = jupyterClient.runTerminalCommand(cmd)
        return res.mapCatching { out ->
            if (!out.contains("DRIVE_CREDS_OK")) {
                throw IllegalStateException(out.ifBlank { "No confirmation from VM credential setup" })
            }
            out
        }
    }

    private fun scheduleDriveTokenRenewal(initialExpiresAtMs: Long = 0L) {
        driveTokenRenewalJob?.cancel()
        driveTokenRenewalJob = scope.launch {
            var nextExpiryMs = initialExpiresAtMs
            while (isDriveBridgeActive && _runtimeState.value is RuntimeSessionState.Connected) {
                val now = System.currentTimeMillis()
                val sleepMs = when {
                    nextExpiryMs > now + 4 * 60_000L ->
                        minOf(15 * 60_000L, nextExpiryMs - now - 3 * 60_000L).coerceAtLeast(60_000L)
                    nextExpiryMs > 0L ->
                        (nextExpiryMs - now).coerceIn(30_000L, 120_000L)
                    else ->
                        5 * 60_000L
                }
                delay(sleepMs)
                if (!isDriveBridgeActive || _runtimeState.value !is RuntimeSessionState.Connected) break
                val refreshed = authRepository.getDriveMountTokenInfo(forceRefresh = false, accountId = accountId)
                if (refreshed != null && refreshed.hasDriveScope) {
                    nextExpiryMs = refreshed.expiresAtMs
                    pushDriveCredentialsToVm(refreshed)
                }
            }
        }
    }

    private fun buildDriveMountPythonScript(): String = """
# Colab MCP Google Drive OAuth Mount (mounts at /content/drive/MyDrive)
import ctypes.util, glob, json, os, shutil, subprocess, sys, time, urllib.request

MOUNT_ROOT = '/content/drive'
MYDRIVE_PATH = '/content/drive/MyDrive'
TOKEN_PATH = '/root/.config/colab_drive/.drive_token.json'
DRIVE_FS_SCRIPT = '/root/.config/colab_drive/drive_fs.py'
LOG_FILE = '/tmp/colab_mcp_drive.log'

def _patch_colab_drive():
    try:
        from google.colab import drive as _gd
        if not hasattr(_gd, '_colab_mcp_orig_mount'):
            _gd._colab_mcp_orig_mount = _gd.mount
        def _safe_mount(mountpoint='/content/drive', force_remount=False, timeout_ms=120000, readonly=False):
            if mountpoint.rstrip('/') == '/content/drive' and os.path.ismount(MYDRIVE_PATH):
                print('Mounted at /content/drive (Colab MCP OAuth Drive bridge)')
                return
            return _gd._colab_mcp_orig_mount(mountpoint, force_remount=force_remount, timeout_ms=timeout_ms, readonly=readonly)
        _gd.mount = _safe_mount
        if not hasattr(_gd, '_colab_mcp_orig_flush'):
            _gd._colab_mcp_orig_flush = getattr(_gd, 'flush_and_unmount', None)
        def _safe_flush(timeout_ms=86400000):
            if os.path.ismount(MYDRIVE_PATH):
                for um in (['fusermount', '-uz', MYDRIVE_PATH], ['fusermount3', '-uz', MYDRIVE_PATH], ['umount', '-l', MYDRIVE_PATH]):
                    if shutil.which(um[0]):
                        subprocess.run(um, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                return
            if _gd._colab_mcp_orig_flush:
                return _gd._colab_mcp_orig_flush(timeout_ms=timeout_ms)
        _gd.flush_and_unmount = _safe_flush
    except Exception:
        pass

def _is_healthy_mount():
    if not os.path.ismount(MYDRIVE_PATH):
        return False
    try:
        os.listdir(MYDRIVE_PATH)
        return True
    except OSError:
        return False

def _ensure_python_fuse():
    if not os.path.exists('/dev/fuse'):
        raise RuntimeError('/dev/fuse is not available in this Colab runtime.')
    has_lib = bool(
        ctypes.util.find_library('fuse3')
        or ctypes.util.find_library('fuse')
        or glob.glob('/lib/*/libfuse*.so*')
        or glob.glob('/usr/lib/*/libfuse*.so*')
    )
    has_fusermount = bool(shutil.which('fusermount') or shutil.which('fusermount3'))
    if not has_lib or not has_fusermount:
        print('Installing libfuse runtime...')
        subprocess.run(
            'apt-get update -qq && (DEBIAN_FRONTEND=noninteractive apt-get install -y -qq libfuse2t64 fuse || DEBIAN_FRONTEND=noninteractive apt-get install -y -qq libfuse2 fuse || DEBIAN_FRONTEND=noninteractive apt-get install -y -qq libfuse2t64 || DEBIAN_FRONTEND=noninteractive apt-get install -y -qq libfuse2) && (ldconfig || true)',
            shell=True,
            check=False,
        )
    if not os.environ.get('FUSE_LIBRARY_NAME') and not ctypes.util.find_library('fuse') and not ctypes.util.find_library('fuse3'):
        for _cand in (
            glob.glob('/lib/*/libfuse.so.2*')
            + glob.glob('/usr/lib/*/libfuse.so.2*')
            + glob.glob('/lib/*/libfuse3.so.3*')
            + glob.glob('/usr/lib/*/libfuse3.so.3*')
        ):
            os.environ['FUSE_LIBRARY_NAME'] = _cand
            break
    need_install = False
    try:
        import mfusepy as _mf  # noqa: F401
        if not hasattr(_mf, 'overrides'):
            need_install = True
    except ImportError:
        need_install = True
    if need_install:
        print('Installing mfusepy Drive FUSE driver...')
        subprocess.check_call([sys.executable, '-m', 'pip', 'install', '-q', '--no-input', '--upgrade', 'mfusepy>=3.0.0'])
        import mfusepy as _mf2  # noqa: F401

def _verify_drive_api():
    with open(TOKEN_PATH, 'r', encoding='utf-8') as f:
        tok = json.load(f)['access_token']
    req = urllib.request.Request(
        'https://www.googleapis.com/drive/v3/files?q=%27root%27+in+parents+and+trashed%3Dfalse&pageSize=5&fields=files(id,name)',
        headers={'Authorization': f'Bearer {tok}'},
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode('utf-8')).get('files', [])

if _is_healthy_mount():
    _patch_colab_drive()
    items = os.listdir(MYDRIVE_PATH)
    print(f'Google Drive is already mounted at {MYDRIVE_PATH} ({len(items)} items)')
else:
    if not os.path.exists(TOKEN_PATH) or not os.path.exists(DRIVE_FS_SCRIPT):
        raise RuntimeError('Drive OAuth config missing on VM. Tap Mount Drive in Colab MCP again.')
    _ensure_python_fuse()
    if shutil.which('pkill'):
        subprocess.run(['pkill', '-f', 'colab_drive/drive_fs.py'], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    for um in (['fusermount', '-uz', MYDRIVE_PATH], ['fusermount3', '-uz', MYDRIVE_PATH], ['umount', '-l', MYDRIVE_PATH]):
        if shutil.which(um[0]):
            subprocess.run(um, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    os.makedirs(MOUNT_ROOT, exist_ok=True)
    if os.path.exists(MYDRIVE_PATH) and not os.path.ismount(MYDRIVE_PATH) and os.listdir(MYDRIVE_PATH):
        backup_dir = os.path.join(MOUNT_ROOT, f'.unmounted_backup_{int(time.time())}')
        os.replace(MYDRIVE_PATH, backup_dir)
        print(f'Moved pre-existing unmounted MyDrive files to {backup_dir}')
    os.makedirs(MYDRIVE_PATH, exist_ok=True)
    if os.path.exists(LOG_FILE):
        os.remove(LOG_FILE)
    print('Mounting Google Drive via pure-Python OAuth FUSE bridge...')
    with open(LOG_FILE, 'ab') as lf:
        proc = subprocess.Popen(
            [sys.executable, DRIVE_FS_SCRIPT, MYDRIVE_PATH],
            stdin=subprocess.DEVNULL,
            stdout=lf,
            stderr=lf,
            start_new_session=True,
        )
    for _ in range(40):
        if _is_healthy_mount() or proc.poll() is not None:
            break
        time.sleep(0.5)
    if not _is_healthy_mount():
        log_tail = ''
        if os.path.exists(LOG_FILE):
            with open(LOG_FILE, 'r', encoding='utf-8', errors='replace') as lf:
                log_tail = '\n'.join(lf.read().splitlines()[-20:])
        try:
            _verify_drive_api()
            api_note = 'Drive API OAuth works, but FUSE mount failed.'
        except Exception as exc:
            api_note = f'Drive API check failed: {exc}'
        raise RuntimeError(f'Mount failed. {api_note}\n{log_tail}'.strip())
    _patch_colab_drive()
    items = sorted(os.listdir(MYDRIVE_PATH))
    preview = ', '.join(items[:8]) + (' ...' if len(items) > 8 else '')
    print(f'Mounted Google Drive at {MYDRIVE_PATH} ({len(items)} items)')
    if preview:
        print('MyDrive:', preview)
""".trimIndent()

    // --- Files & Terminal ---

    suspend fun listFiles(path: String = "", actor: ActorSource = ActorSource.USER_GUI): Result<List<RemoteFileItem>> {
        val res = jupyterClient.listFiles(path)
        res.onSuccess { items ->
            _currentDirectory.value = path
            _files.value = items
        }
        return res
    }

    suspend fun readFile(path: String): Result<Pair<String, String>> = jupyterClient.readFile(path)

    suspend fun writeFile(
        path: String,
        content: String,
        isBase64: Boolean = false,
        actor: ActorSource = ActorSource.USER_GUI
    ): Result<Unit> {
        val res = jupyterClient.writeFile(path, content, isBase64)
        if (res.isSuccess) {
            emitEvent(actor, "${actorLabel(actor)} wrote $path")
            listFiles(_currentDirectory.value, actor)
        }
        return res
    }

    suspend fun deleteFile(path: String, actor: ActorSource = ActorSource.USER_GUI): Result<Unit> {
        val res = jupyterClient.deleteFile(path)
        if (res.isSuccess) {
            emitEvent(actor, "${actorLabel(actor)} deleted $path")
            listFiles(_currentDirectory.value, actor)
        }
        return res
    }

    // --- Full file-manager operations (Files tab) ---

    /** Lists a directory WITHOUT changing the Files tab's current location (destination pickers). */
    suspend fun listDirectory(path: String): Result<List<RemoteFileItem>> =
        jupyterClient.listFiles(path.trim('/'))

    suspend fun getRemoteFile(path: String): Result<RemoteFileItem> =
        jupyterClient.getFileInfo(path.trim('/'))

    suspend fun createDirectory(path: String, actor: ActorSource = ActorSource.USER_GUI): Result<Unit> {
        val target = path.trim('/')
        if (target.isBlank()) return Result.failure(IllegalArgumentException("Enter a folder name"))
        val res = jupyterClient.createDirectory(target)
        if (res.isSuccess) {
            emitEvent(actor, "${actorLabel(actor)} created folder $target")
            listFiles(_currentDirectory.value, actor)
        }
        return res
    }

    /** Creates a new empty .ipynb on the VM without switching the open notebook. */
    suspend fun createNotebookFile(path: String, actor: ActorSource = ActorSource.USER_GUI): Result<Unit> {
        val target = path.trim('/').let {
            if (it.endsWith(".ipynb", ignoreCase = true)) it else "$it.ipynb"
        }
        if (target.substringAfterLast("/").isBlank()) {
            return Result.failure(IllegalArgumentException("Enter a notebook name"))
        }
        val doc = NotebookDocument(name = target.substringAfterLast("/"))
        val res = jupyterClient.writeFile(target, IpynbSerializer.toIpynbJson(doc), isBase64 = false, type = "notebook")
        if (res.isSuccess) {
            emitEvent(actor, "${actorLabel(actor)} created notebook $target")
            listFiles(_currentDirectory.value, actor)
        }
        return res
    }

    private fun joinRemotePath(dir: String, name: String): String {
        val d = dir.trim('/')
        val n = name.trim('/')
        return if (d.isEmpty()) n else "$d/$n"
    }

    suspend fun renameFile(oldPath: String, newPath: String, actor: ActorSource = ActorSource.USER_GUI): Result<Unit> {
        val src = oldPath.trim('/')
        val target = newPath.trim('/')
        if (target.isBlank() || target == src) {
            return Result.failure(IllegalArgumentException("Enter a different name"))
        }
        val res = jupyterClient.renameFile(src, target)
        if (res.isSuccess) {
            if (_notebook.value.path == src) {
                _notebook.update { it.copy(path = target, name = target.substringAfterLast("/")) }
            }
            emitEvent(actor, "${actorLabel(actor)} renamed $src to $target")
            listFiles(_currentDirectory.value, actor)
        }
        return res
    }

    suspend fun copyFileTo(srcPath: String, destDir: String, actor: ActorSource = ActorSource.USER_GUI): Result<Unit> {
        val src = srcPath.trim('/')
        val dest = joinRemotePath(destDir, src.substringAfterLast("/"))
        if (dest == src) {
            return Result.failure(IllegalArgumentException("Source and destination are the same"))
        }
        if (jupyterClient.getFileInfo(dest).isSuccess) {
            return Result.failure(IllegalStateException("${dest.substringAfterLast("/")} already exists there"))
        }
        val res = jupyterClient.copyFile(src, dest)
        if (res.isSuccess) {
            emitEvent(actor, "${actorLabel(actor)} copied $src to $dest")
            listFiles(_currentDirectory.value, actor)
        }
        return res
    }

    suspend fun moveFileTo(srcPath: String, destDir: String, actor: ActorSource = ActorSource.USER_GUI): Result<Unit> {
        val src = srcPath.trim('/')
        val dest = joinRemotePath(destDir, src.substringAfterLast("/"))
        if (dest == src) {
            return Result.failure(IllegalArgumentException("Source and destination are the same folder"))
        }
        if (jupyterClient.getFileInfo(dest).isSuccess) {
            return Result.failure(IllegalStateException("${dest.substringAfterLast("/")} already exists there"))
        }
        val res = jupyterClient.renameFile(src, dest)
        if (res.isSuccess) {
            if (_notebook.value.path == src) {
                _notebook.update { it.copy(path = dest, name = dest.substringAfterLast("/")) }
            }
            emitEvent(actor, "${actorLabel(actor)} moved $src to $dest")
            listFiles(_currentDirectory.value, actor)
        }
        return res
    }

    // ── Folder size / zip / unzip (silent kernel Python) ────────────────────

    private fun pyStringLiteral(value: String): String = buildString {
        append('"')
        value.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }

    private fun absoluteRemotePath(path: String): String {
        val clean = path.trim('/')
        return if (clean.isEmpty()) "/content" else "/content/$clean"
    }

    /** Recursive on-disk size of a folder (Jupyter contents API reports no size for directories). */
    suspend fun folderSizeBytes(path: String): Result<Long> {
        val rel = path.trim('/')
        val abs = absoluteRemotePath(rel)
        val code = """
            import os
            def _colab_folder_size(p):
                total = 0
                for root, dirs, files in os.walk(p):
                    for name in files:
                        try:
                            total += os.path.getsize(os.path.join(root, name))
                        except OSError:
                            pass
                return total
            _target_abs = ${pyStringLiteral(abs)}
            _target = _target_abs if os.path.exists(_target_abs) else ${pyStringLiteral(rel)}
            print("COLABSIZE=" + str(_colab_folder_size(_target)))
        """.trimIndent()
        val out = jupyterClient.executeCodeAndCollect(code, timeoutMs = 180_000L)
            .getOrElse { return Result.failure(it) }
        val size = Regex("COLABSIZE=(\\d+)").find(out)?.groupValues?.get(1)?.toLongOrNull()
        return if (size != null) {
            Result.success(size)
        } else {
            Result.failure(IllegalStateException("Could not measure folder size"))
        }
    }

    /** Compresses a file/folder to `<name>.zip` next to it (…(1).zip, …(2).zip on collision). */
    suspend fun zipItem(srcPath: String, actor: ActorSource = ActorSource.USER_GUI): Result<String> {
        val src = srcPath.trim('/')
        if (src.isBlank()) return Result.failure(IllegalArgumentException("Nothing to zip"))
        val name = src.substringAfterLast("/")
        val parent = src.substringBeforeLast("/", "")
        var dest = joinRemotePath(parent, "$name.zip")
        var counter = 1
        while (jupyterClient.getFileInfo(dest).isSuccess) {
            dest = joinRemotePath(parent, "$name ($counter).zip")
            counter++
        }
        val absSrc = absoluteRemotePath(src)
        val absDest = absoluteRemotePath(dest)
        val code = """
            import os, zipfile
            def _colab_zip(src, dst):
                with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED) as z:
                    if os.path.isdir(src):
                        base = os.path.dirname(src.rstrip("/"))
                        for root, dirs, files in os.walk(src):
                            for fname in files:
                                full = os.path.join(root, fname)
                                z.write(full, os.path.relpath(full, base))
                    else:
                        z.write(src, os.path.basename(src.rstrip("/")))
            _src_abs = ${pyStringLiteral(absSrc)}
            _src = _src_abs if os.path.exists(_src_abs) else ${pyStringLiteral(src)}
            _dst = ${pyStringLiteral(absDest)} if _src == _src_abs else ${pyStringLiteral(dest)}
            _colab_zip(_src, _dst)
            print("COLABZIP=" + str(os.path.getsize(_dst)))
        """.trimIndent()
        val out = jupyterClient.executeCodeAndCollect(code, timeoutMs = 600_000L)
            .getOrElse { return Result.failure(it) }
        val reported = Regex("COLABZIP=(\\d+)").find(out)?.groupValues?.get(1)?.toLongOrNull()
        if (reported == null || reported <= 0L) {
            return Result.failure(IllegalStateException("Zip failed on the VM"))
        }
        emitEvent(actor, "${actorLabel(actor)} zipped $src to $dest")
        listFiles(_currentDirectory.value, actor)
        return Result.success(dest)
    }

    /** Extracts a zip archive into [destDir] (zip-slip guarded). */
    suspend fun unzipItem(
        srcPath: String,
        destDir: String,
        actor: ActorSource = ActorSource.USER_GUI
    ): Result<String> {
        val src = srcPath.trim('/')
        val dest = destDir.trim('/')
        if (!src.endsWith(".zip", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("Not a zip file"))
        }
        val absSrc = absoluteRemotePath(src)
        val absDest = absoluteRemotePath(dest)
        val code = """
            import os, zipfile
            def _colab_unzip(src, dst):
                os.makedirs(dst, exist_ok=True)
                root = os.path.abspath(dst)
                count = 0
                with zipfile.ZipFile(src) as z:
                    for member in z.infolist():
                        target = os.path.abspath(os.path.join(root, member.filename))
                        if target != root and not target.startswith(root + os.sep):
                            continue
                        if member.is_dir():
                            os.makedirs(target, exist_ok=True)
                        else:
                            os.makedirs(os.path.dirname(target), exist_ok=True)
                            with z.open(member) as f_in, open(target, "wb") as f_out:
                                while True:
                                    chunk = f_in.read(131072)
                                    if not chunk:
                                        break
                                    f_out.write(chunk)
                            count += 1
                return count
            _src_abs = ${pyStringLiteral(absSrc)}
            _src = _src_abs if os.path.exists(_src_abs) else ${pyStringLiteral(src)}
            _dst = ${pyStringLiteral(absDest)} if _src == _src_abs else ${pyStringLiteral(dest)}
            print("COLABUNZIP=" + str(_colab_unzip(_src, _dst)))
        """.trimIndent()
        val out = jupyterClient.executeCodeAndCollect(code, timeoutMs = 600_000L)
            .getOrElse { return Result.failure(it) }
        val count = Regex("COLABUNZIP=(\\d+)").find(out)?.groupValues?.get(1)?.toLongOrNull()
        if (count == null) {
            return Result.failure(IllegalStateException("Extract failed on the VM"))
        }
        emitEvent(actor, "${actorLabel(actor)} extracted $src to ${dest.ifBlank { "/content" }}")
        listFiles(_currentDirectory.value, actor)
        return Result.success(dest)
    }

    suspend fun connectInteractiveTerminal(rows: Int = 34, cols: Int = 64): Result<String> {
        if (_runtimeState.value !is RuntimeSessionState.Connected) {
            return Result.failure(IllegalStateException("No active Colab runtime"))
        }
        return jupyterClient.ensureInteractiveTerminalConnected(rows, cols)
    }

    fun sendTerminalInput(rawInput: String) {
        if (rawInput.isEmpty()) return
        if (!jupyterClient.sendInteractiveTerminalInput(rawInput)) {
            if (_runtimeState.value is RuntimeSessionState.Connected) {
                scope.launch {
                    val res = jupyterClient.ensureInteractiveTerminalConnected()
                    if (res.isSuccess) {
                        jupyterClient.sendInteractiveTerminalInput(rawInput)
                    } else {
                        ptyBuffer.appendChunk("\r\n\u001B[31m${res.exceptionOrNull()?.message ?: "Unable to connect PTY"}\u001B[0m\r\n")
                        _terminalLines.value = ptyBuffer.snapshotLines()
                    }
                }
            }
        }
    }

    fun resizeTerminalPty(rows: Int, cols: Int) {
        jupyterClient.resizeInteractiveTerminal(rows, cols)
    }

    fun clearTerminalScreen() {
        ptyBuffer.clear()
        _terminalLines.value = emptyList()
        // Send Ctrl+L so bash redraws the clean prompt cleanly on top
        jupyterClient.sendInteractiveTerminalInput("\u000C")
    }

    suspend fun restartInteractiveTerminal(rows: Int = 34, cols: Int = 64): Result<String> {
        ptyBuffer.clear()
        _terminalLines.value = listOf("\u001B[33mReattaching Colab bash PTY...\u001B[0m")
        return jupyterClient.restartInteractiveTerminal(rows, cols)
    }

    suspend fun runShellCommand(
        command: String,
        actor: ActorSource = ActorSource.USER_GUI
    ): Result<String> {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return Result.success("")
        _terminalEntries.update { it + TerminalEntry(text = "$ $trimmed", isCommand = true) }
        val res = jupyterClient.runTerminalCommand(trimmed)
        res.onSuccess { out ->
            if (out.isNotBlank()) {
                _terminalEntries.update { it + TerminalEntry(text = out) }
            }
            if (actor == ActorSource.MCP_AGENT) {
                ptyBuffer.appendChunk("\r\n\u001B[36m[MCP]$ $trimmed\u001B[0m\r\n${out.replace("\n", "\r\n")}\r\n")
                _terminalLines.value = ptyBuffer.snapshotLines()
            }
        }.onFailure { err ->
            _terminalEntries.update {
                it + TerminalEntry(text = err.message ?: "Command failed", isError = true)
            }
        }
        return res
    }

    // --- MCP Server / Tunnel / Approval ---

    fun updateMcpServerState(state: McpServerState) {
        _mcpServerState.value = state
    }

    fun updateTunnelState(state: TunnelState) {
        _tunnelState.value = state
    }

    suspend fun logMcpAudit(
        method: String,
        toolName: String?,
        argsSummary: String,
        durationMs: Long,
        status: String
    ) {
        database.mcpAuditDao().insertLog(
            McpAuditEntity(
                timestampMs = System.currentTimeMillis(),
                method = method,
                toolName = toolName,
                argsSummary = argsSummary.take(180),
                durationMs = durationMs,
                status = status
            )
        )
    }

    suspend fun clearAuditLogs() {
        database.mcpAuditDao().clearAll()
    }

    suspend fun requestExecutionApprovalIfEnabled(toolName: String, summary: String): Boolean {
        val prefs = preferencesRepository.preferencesFlow.first()
        if (!prefs.confirmCodeExecution) return true

        val approvalId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Boolean>()
        approvalWaiters[approvalId] = deferred
        _pendingApproval.value = PendingExecutionApproval(
            id = approvalId,
            toolName = toolName,
            summary = summary
        )
        return try {
            withTimeout(30_000L) { deferred.await() }
        } catch (_: Throwable) {
            false
        } finally {
            approvalWaiters.remove(approvalId)
            if (_pendingApproval.value?.id == approvalId) {
                _pendingApproval.value = null
            }
        }
    }

    fun resolveExecutionApproval(approvalId: String, approved: Boolean) {
        approvalWaiters.remove(approvalId)?.complete(approved)
        if (_pendingApproval.value?.id == approvalId) {
            _pendingApproval.value = null
        }
    }

    // --- Internal Helpers ---

    private fun updateCellInternal(cellId: String, transform: (NotebookCell) -> NotebookCell) {
        _notebook.update { doc ->
            doc.copy(cells = doc.cells.map { if (it.cellId == cellId) transform(it) else it })
        }
    }

    private fun updateKernelStatus(kernelState: String) {
        _runtimeState.update { state ->
            if (state is RuntimeSessionState.Connected) {
                state.copy(runtime = state.runtime.copy(kernelState = kernelState))
            } else state
        }
    }

    private suspend fun persistCurrentNotebook() {
        val doc = _notebook.value
        database.cachedNotebookDao().upsertNotebook(
            CachedNotebookEntity(
                id = cachedNotebookKey(),
                name = doc.name,
                remotePath = doc.path,
                ipynbJson = IpynbSerializer.toIpynbJson(doc, pretty = false),
                isDirty = doc.isDirty,
                updatedAtMs = doc.updatedAtMs
            )
        )
    }

    suspend fun disposeSession(disconnectRemote: Boolean) {
        if (disconnectRemote && _runtimeState.value is RuntimeSessionState.Connected) {
            runCatching { disconnectRuntime(ActorSource.USER_GUI) }
        } else {
            cleanupLocalRuntimeSession("Session closed")
        }
        scope.cancel()
    }

    private suspend fun recordCellHistory(cellId: String, source: String, actor: ActorSource) {
        database.cellHistoryDao().insertHistory(
            CellHistoryEntity(
                notebookId = _notebook.value.id,
                cellId = cellId,
                source = source,
                actor = actor.name,
                timestampMs = System.currentTimeMillis()
            )
        )
    }

    private fun emitEvent(actor: ActorSource, message: String, targetCellId: String? = null) {
        _workspaceEvents.tryEmit(
            WorkspaceEvent(actor = actor, message = message, targetCellId = targetCellId)
        )
    }

    private fun actorLabel(actor: ActorSource): String =
        if (actor == ActorSource.MCP_AGENT) "MCP Agent" else "User"

    private fun defaultCatalogSpecs(): List<RuntimeSpec> = listOf(
        RuntimeSpec("VARIANT_CPU_NONE_SHAPE_STANDARD", "CPU", "NONE", "VARIANT_CPU", "Shared CPU", "12.7 GB RAM", true, "SHAPE_STANDARD"),
        RuntimeSpec("VARIANT_GPU_T4_SHAPE_STANDARD", "GPU (T4)", "T4", "VARIANT_GPU", "15 GB VRAM", "12.7 GB RAM", true, "SHAPE_STANDARD"),
        RuntimeSpec("VARIANT_GPU_L4_SHAPE_STANDARD", "GPU (L4)", "L4", "VARIANT_GPU", "24 GB VRAM", "53 GB RAM", true, "SHAPE_STANDARD"),
        RuntimeSpec("VARIANT_GPU_A100_SHAPE_STANDARD", "GPU (A100)", "A100", "VARIANT_GPU", "40 GB VRAM", "83.5 GB RAM", true, "SHAPE_STANDARD"),
        RuntimeSpec("VARIANT_TPU_V5E1_SHAPE_STANDARD", "TPU (v5e)", "V5E1", "VARIANT_TPU", "TPU Matrix", "48 GB RAM", true, "SHAPE_STANDARD")
    )
}
