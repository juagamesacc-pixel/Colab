package com.jua.colab.data.jupyter

import com.jua.colab.domain.model.CellOutput
import com.jua.colab.domain.model.RemoteFileItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import android.util.Base64
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed interface JupyterIopubEvent {
    val parentMsgId: String

    data class KernelStatus(override val parentMsgId: String, val state: String) : JupyterIopubEvent
    data class ExecuteInput(override val parentMsgId: String, val executionCount: Int) : JupyterIopubEvent
    data class Output(
        override val parentMsgId: String,
        val output: CellOutput,
        val isUpdate: Boolean = false
    ) : JupyterIopubEvent
    data class ClearOutput(override val parentMsgId: String, val wait: Boolean) : JupyterIopubEvent
    data class ExecuteReply(
        override val parentMsgId: String,
        val status: String,
        val executionCount: Int?,
        val ename: String?,
        val evalue: String?,
        val traceback: List<String>
    ) : JupyterIopubEvent

    data class InputRequest(
        override val parentMsgId: String,
        val prompt: String,
        val password: Boolean
    ) : JupyterIopubEvent

    data class ColabRequest(
        override val parentMsgId: String,
        val header: JSONObject,
        val colabMsgId: Int,
        val requestType: String,
        val requestPayload: JSONObject
    ) : JupyterIopubEvent

    data class CommOpen(
        override val parentMsgId: String,
        val commId: String,
        val targetName: String,
        val data: JSONObject
    ) : JupyterIopubEvent

    data class CommMsg(
        override val parentMsgId: String,
        val commId: String,
        val data: JSONObject
    ) : JupyterIopubEvent

    data class CommClose(
        override val parentMsgId: String,
        val commId: String
    ) : JupyterIopubEvent

    data class ConnectionError(override val parentMsgId: String, val message: String) : JupyterIopubEvent
}

data class JupyterSessionHandle(
    val sessionId: String,
    val kernelId: String
)

data class RuntimeProxyPingResult(
    val httpCode: Int,
    val kernelExecutionState: String?,
    val isReachable: Boolean
)

sealed interface TerminalConnectionStatus {
    data object Disconnected : TerminalConnectionStatus
    data object Connecting : TerminalConnectionStatus
    data class Connected(val termName: String) : TerminalConnectionStatus
    data class Error(val message: String) : TerminalConnectionStatus
}

class JupyterSessionClient {

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val TERMINAL_ANSI_REGEX = Regex(
            """\u001B(?:\[[0-9;?]*[ -/]*[@-~]|\][^\u0007\u001B]*(?:\u0007|\u001B\\)|[()][AB012])|\u0007"""
        )
    }

    @Volatile
    private var proxyBaseUrl: String = ""

    @Volatile
    private var proxyToken: String = ""

    private val wsMutex = Mutex()
    private val termWsMutex = Mutex()

    @Volatile
    private var kernelSocket: WebSocket? = null

    @Volatile
    private var currentKernelId: String? = null

    @Volatile
    private var isSocketOpen: Boolean = false

    @Volatile
    private var openDeferred: CompletableDeferred<Unit>? = null

    @Volatile
    private var terminalSocket: WebSocket? = null

    @Volatile
    private var currentTermName: String? = null

    @Volatile
    private var isTerminalOpen: Boolean = false

    @Volatile
    private var terminalOpenDeferred: CompletableDeferred<Unit>? = null

    private val sessionClientId = UUID.randomUUID().toString()
    @Volatile
    private var lastInputRequestHeader: JSONObject? = null

    private val _iopubEvents = MutableSharedFlow<JupyterIopubEvent>(
        replay = 0,
        extraBufferCapacity = 1024,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val iopubEvents: SharedFlow<JupyterIopubEvent> = _iopubEvents.asSharedFlow()

    private val _terminalOutputChunks = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val terminalOutputChunks: SharedFlow<String> = _terminalOutputChunks.asSharedFlow()

    private val _isKernelReconnecting = MutableStateFlow(false)
    val isKernelReconnecting: StateFlow<Boolean> = _isKernelReconnecting.asStateFlow()

    private val _terminalConnectionStatus = MutableStateFlow<TerminalConnectionStatus>(
        TerminalConnectionStatus.Disconnected
    )
    val terminalConnectionStatus: StateFlow<TerminalConnectionStatus> =
        _terminalConnectionStatus.asStateFlow()

    private val proxyHeaderInterceptor = Interceptor { chain ->
        val builder = chain.request().newBuilder()
        if (proxyToken.isNotBlank()) {
            builder.header("X-Colab-Runtime-Proxy-Token", proxyToken)
        }
        builder.header("X-Colab-Client-Agent", "colab-mcp-android")
        chain.proceed(builder.build())
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(proxyHeaderInterceptor)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    // WebSockets should never timeout due to quiet kernel periods (e.g. long downloads/inference);
    // pingInterval detects broken links without tearing down silent running cells.
    private val wsClient: OkHttpClient = client.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private val downloadClient: OkHttpClient = client.newBuilder()
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    fun configure(baseUrl: String, token: String) {
        val cleanUrl = baseUrl.trimEnd('/')
        if (proxyBaseUrl.isNotBlank() && proxyBaseUrl != cleanUrl) {
            disconnect()
        }
        proxyBaseUrl = cleanUrl
        proxyToken = token
    }

    fun updateProxyToken(token: String) {
        proxyToken = token
    }

    fun isKernelConnected(): Boolean = kernelSocket != null && isSocketOpen

    suspend fun attachOrCreateSession(notebookName: String): Result<JupyterSessionHandle> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            // 1. Check existing Jupyter sessions so we reattach to any running training kernel
            val existingSession = findExistingSession(base, notebookName)
            if (existingSession != null) {
                ensureKernelConnected(existingSession.kernelId)
                return@runCatching existingSession
            }

            // 2. Check existing kernels directly if no named session is listed
            val existingKernelId = findExistingKernelId(base)
            if (!existingKernelId.isNullOrBlank()) {
                ensureKernelConnected(existingKernelId)
                return@runCatching JupyterSessionHandle(sessionId = existingKernelId, kernelId = existingKernelId)
            }

            // 3. Otherwise create a fresh session
            createSession(notebookName).getOrThrow()
        }
    }

    private fun findExistingSession(base: String, notebookName: String): JupyterSessionHandle? {
        return runCatching {
            val req = Request.Builder()
                .url("$base/api/sessions")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val arr = JSONArray(resp.body?.string().orEmpty())
                var fallback: JupyterSessionHandle? = null
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val sessionId = obj.optString("id")
                    val kernelId = obj.optJSONObject("kernel")?.optString("id").orEmpty()
                    if (sessionId.isBlank() || kernelId.isBlank()) continue
                    val handle = JupyterSessionHandle(sessionId = sessionId, kernelId = kernelId)
                    val path = obj.optString("path")
                    val name = obj.optString("name")
                    if (name == notebookName || path == notebookName || path.endsWith("/$notebookName")) {
                        return@runCatching handle
                    }
                    if (fallback == null) fallback = handle
                }
                fallback
            }
        }.getOrNull()
    }

    private fun findExistingKernelId(base: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url("$base/api/kernels")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val arr = JSONArray(resp.body?.string().orEmpty())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id")
                    if (id.isNotBlank()) return@runCatching id
                }
                null
            }
        }.getOrNull()
    }

    suspend fun createSession(notebookName: String): Result<JupyterSessionHandle> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val payload = JSONObject().apply {
                put("path", notebookName)
                put("name", notebookName)
                put("type", "notebook")
                put("kernel", JSONObject().apply { put("name", "python3") })
            }

            var lastError: Throwable? = null
            var handle: JupyterSessionHandle? = null

            for (attempt in 0 until 4) {
                if (attempt > 0) delay(650L * attempt)
                try {
                    val req = Request.Builder()
                        .url("$base/api/sessions")
                        .post(payload.toString().toRequestBody(JSON_MEDIA))
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            throw IOException("Jupyter session failed (${resp.code}): ${body.take(180)}")
                        }
                        val json = JSONObject(body)
                        val sessionId = json.getString("id")
                        val kernelId = json.getJSONObject("kernel").getString("id")
                        handle = JupyterSessionHandle(sessionId = sessionId, kernelId = kernelId)
                    }
                    if (handle != null) break
                } catch (t: Throwable) {
                    lastError = t
                }
            }

            val created = handle ?: throw (lastError ?: IOException("Failed to create Jupyter session"))
            ensureKernelConnected(created.kernelId)
            created
        }
    }

    suspend fun ensureKernelConnected(kernelId: String) {
        if (currentKernelId == kernelId && kernelSocket != null && isSocketOpen) return

        val base = requireBaseUrl()
        val deferredToAwait: CompletableDeferred<Unit> = wsMutex.withLock {
            if (currentKernelId == kernelId && kernelSocket != null && isSocketOpen) {
                return
            }
            openDeferred?.takeIf { currentKernelId == kernelId && !it.isCompleted }?.let {
                return@withLock it
            }

            // Close stale socket if any
            isSocketOpen = false
            kernelSocket?.close(1000, "Reconnecting kernel")
            kernelSocket = null
            currentKernelId = kernelId

            val freshDeferred = CompletableDeferred<Unit>()
            openDeferred = freshDeferred
            openSocketInternal(base, kernelId, includeColabOrigin = false, deferred = freshDeferred)
            freshDeferred
        }

        try {
            withTimeout(12_000L) {
                deferredToAwait.await()
            }
        } catch (firstErr: Throwable) {
            // Some Colab runtime proxies enforce Origin=colab.research.google.com on WS upgrade
            val retryDeferred = wsMutex.withLock {
                if (currentKernelId == kernelId && kernelSocket != null && isSocketOpen) {
                    return
                }
                isSocketOpen = false
                kernelSocket?.close(1000, "Retry with Colab origin")
                kernelSocket = null
                val d = CompletableDeferred<Unit>()
                openDeferred = d
                openSocketInternal(base, kernelId, includeColabOrigin = true, deferred = d)
                d
            }
            try {
                withTimeout(12_000L) {
                    retryDeferred.await()
                }
            } catch (secondErr: Throwable) {
                throw IOException(
                    secondErr.message ?: firstErr.message ?: "Unable to open Colab kernel WebSocket"
                )
            }
        }
    }

    private fun openSocketInternal(
        base: String,
        kernelId: String,
        includeColabOrigin: Boolean,
        deferred: CompletableDeferred<Unit>
    ) {
        val wsBase = base.replaceFirst("^https://".toRegex(), "wss://")
            .replaceFirst("^http://".toRegex(), "ws://")
        val encSession = URLEncoder.encode(sessionClientId, "UTF-8")
        val tokenQuery = if (proxyToken.isNotBlank()) {
            "&colab-runtime-proxy-token=${URLEncoder.encode(proxyToken, "UTF-8")}"
        } else {
            ""
        }
        val wsUrl = "$wsBase/api/kernels/$kernelId/channels?session_id=$encSession$tokenQuery"

        val reqBuilder = Request.Builder().url(wsUrl)
        if (includeColabOrigin) {
            reqBuilder.header("Origin", "https://colab.research.google.com")
        }

        kernelSocket = wsClient.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (openDeferred === deferred || kernelSocket === webSocket) {
                    kernelSocket = webSocket
                    isSocketOpen = true
                    _isKernelReconnecting.value = false
                    deferred.complete(Unit)
                } else {
                    webSocket.close(1000, "Superseded kernel socket")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (kernelSocket === webSocket || openDeferred === deferred) {
                    parseJupyterFrame(text)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                if (kernelSocket === webSocket || openDeferred === deferred) {
                    decodeBinaryJupyterFrame(bytes)?.let { parseJupyterFrame(it) }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val codeInfo = response?.let { "HTTP ${it.code} ${it.message}".trim() }
                val errMsg = listOfNotNull(codeInfo, t.message).joinToString(": ")
                    .ifBlank { "Kernel WebSocket connection failed" }
                val isCurrent = kernelSocket === webSocket || openDeferred === deferred
                if (isCurrent) {
                    isSocketOpen = false
                    kernelSocket = null
                }
                deferred.completeExceptionally(IOException(errMsg, t))
                if (isCurrent) {
                    _iopubEvents.tryEmit(
                        JupyterIopubEvent.ConnectionError(
                            parentMsgId = "",
                            message = errMsg
                        )
                    )
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val isCurrent = kernelSocket === webSocket || openDeferred === deferred
                if (isCurrent) {
                    isSocketOpen = false
                    kernelSocket = null
                }
                if (code != 1000) {
                    val msg = "Kernel channel closed ($code${if (reason.isNotBlank()) ": $reason" else ""})"
                    deferred.completeExceptionally(IOException(msg))
                    if (isCurrent) {
                        _iopubEvents.tryEmit(
                            JupyterIopubEvent.ConnectionError(parentMsgId = "", message = msg)
                        )
                    }
                }
            }
        })
    }

    fun sendExecuteRequest(code: String, msgId: String = UUID.randomUUID().toString()): String {
        val ws = kernelSocket?.takeIf { isSocketOpen }
            ?: throw IOException("Kernel WebSocket is not connected")
        val msg = JSONObject().apply {
            put("header", JSONObject().apply {
                put("msg_id", msgId)
                put("username", "colab_mcp")
                put("session", sessionClientId)
                put("date", utcIsoTimestamp())
                put("msg_type", "execute_request")
                put("version", "5.3")
            })
            put("parent_header", JSONObject())
            put("metadata", JSONObject())
            put("channel", "shell")
            put("buffers", JSONArray())
            put("content", JSONObject().apply {
                put("code", code)
                put("silent", false)
                put("store_history", true)
                put("user_expressions", JSONObject())
                put("allow_stdin", true)
                put("stop_on_error", true)
            })
        }
        val sent = ws.send(msg.toString())
        if (!sent) throw IOException("Failed to send execute_request over kernel WebSocket")
        return msgId
    }

    fun sendSilentExecuteRequest(code: String, msgId: String = UUID.randomUUID().toString()): Boolean {
        val ws = kernelSocket?.takeIf { isSocketOpen } ?: return false
        val msg = JSONObject().apply {
            put("header", JSONObject().apply {
                put("msg_id", msgId)
                put("username", "colab_mcp")
                put("session", sessionClientId)
                put("date", utcIsoTimestamp())
                put("msg_type", "execute_request")
                put("version", "5.3")
            })
            put("parent_header", JSONObject())
            put("metadata", JSONObject())
            put("channel", "shell")
            put("buffers", JSONArray())
            put("content", JSONObject().apply {
                put("code", code)
                put("silent", true)
                put("store_history", false)
                put("user_expressions", JSONObject())
                put("allow_stdin", false)
                put("stop_on_error", false)
            })
        }
        return ws.send(msg.toString())
    }

    /**
     * Runs [code] silently on the kernel and collects its stdout until the
     * kernel goes idle for this request. Used for background maintenance
     * (folder sizes, zip/unzip) without touching notebook cells.
     */
    suspend fun executeCodeAndCollect(code: String, timeoutMs: Long): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                coroutineScope {
                    val msgId = UUID.randomUUID().toString()
                    val stdout = StringBuilder()
                    val stderr = StringBuilder()
                    var errorText: String? = null
                    val done = CompletableDeferred<Unit>()
                    val collectJob = async {
                        iopubEvents.collect { event ->
                            if (event is JupyterIopubEvent.ConnectionError) {
                                errorText = event.message
                                done.complete(Unit)
                                return@collect
                            }
                            if (event.parentMsgId != msgId) return@collect
                            when (event) {
                                is JupyterIopubEvent.Output -> {
                                    when (val out = event.output) {
                                        is CellOutput.Stream -> {
                                            if (out.name == "stderr") stderr.append(out.text) else stdout.append(out.text)
                                        }
                                        is CellOutput.ErrorOutput -> {
                                            errorText = "${out.ename}: ${out.evalue}"
                                        }
                                        else -> Unit
                                    }
                                }
                                is JupyterIopubEvent.ExecuteReply -> {
                                    if (event.status == "error") {
                                        errorText = listOfNotNull(event.ename, event.evalue)
                                            .joinToString(": ")
                                            .ifBlank { event.traceback.joinToString("\n") }
                                    }
                                }
                                is JupyterIopubEvent.KernelStatus -> {
                                    if (event.state == "idle") done.complete(Unit)
                                }
                                else -> Unit
                            }
                        }
                    }
                    val sent = sendSilentExecuteRequest(code, msgId)
                    if (!sent) {
                        collectJob.cancel()
                        throw IOException("Kernel WebSocket is not connected")
                    }
                    try {
                        withTimeoutOrNull(timeoutMs) { done.await() }
                            ?: throw IOException("Kernel execution timed out")
                    } finally {
                        collectJob.cancel()
                    }
                    errorText?.let { err ->
                        throw IOException(err.ifBlank { stderr.toString().trim() })
                    }
                    stdout.toString()
                }
            }
        }

    fun sendInputReply(value: String, parentMsgId: String = ""): Boolean {
        val ws = kernelSocket ?: return false
        val msgId = UUID.randomUUID().toString()
        val parentHeader = lastInputRequestHeader ?: JSONObject().apply {
            if (parentMsgId.isNotBlank()) put("msg_id", parentMsgId)
        }
        val msg = JSONObject().apply {
            put("header", JSONObject().apply {
                put("msg_id", msgId)
                put("username", "colab-user")
                put("session", sessionClientId)
                put("date", utcIsoTimestamp())
                put("msg_type", "input_reply")
                put("version", "5.3")
            })
            put("parent_header", parentHeader)
            put("metadata", JSONObject())
            put("channel", "stdin")
            put("buffers", JSONArray())
            put("content", JSONObject().apply {
                put("value", value)
            })
        }
        return ws.send(msg.toString())
    }

    fun sendColabReply(
        parentHeader: JSONObject,
        colabMsgId: Int,
        data: Any? = null,
        error: String? = null
    ): Boolean {
        val ws = kernelSocket ?: return false
        val msgId = UUID.randomUUID().toString()
        val replyPayload = JSONObject().apply {
            put("type", "colab_reply")
            put("colab_msg_id", colabMsgId)
            if (data != null) put("data", data)
            if (!error.isNullOrBlank()) put("error", error)
        }
        val msg = JSONObject().apply {
            put("header", JSONObject().apply {
                put("msg_id", msgId)
                put("username", "colab-user")
                put("session", sessionClientId)
                put("date", utcIsoTimestamp())
                put("msg_type", "input_reply")
                put("version", "5.3")
            })
            put("parent_header", parentHeader)
            put("metadata", JSONObject().apply {
                put("colab_msg_id", colabMsgId)
                put("colab_request_type", "colab_reply")
            })
            put("channel", "stdin")
            put("buffers", JSONArray())
            put("content", JSONObject().apply {
                put("value", replyPayload)
            })
        }
        return ws.send(msg.toString())
    }

    fun sendKernelInfoRequest(msgId: String = UUID.randomUUID().toString()): Boolean {
        val ws = kernelSocket?.takeIf { isSocketOpen } ?: return false
        val msg = JSONObject().apply {
            put("header", JSONObject().apply {
                put("msg_id", msgId)
                put("username", "colab_mcp")
                put("session", sessionClientId)
                put("date", utcIsoTimestamp())
                put("msg_type", "kernel_info_request")
                put("version", "5.3")
            })
            put("parent_header", JSONObject())
            put("metadata", JSONObject())
            put("channel", "shell")
            put("buffers", JSONArray())
            put("content", JSONObject())
        }
        return ws.send(msg.toString())
    }

    suspend fun pingRuntimeProxyActivity(kernelId: String?): RuntimeProxyPingResult = withContext(Dispatchers.IO) {
        val base = proxyBaseUrl
        if (base.isBlank()) {
            return@withContext RuntimeProxyPingResult(httpCode = 0, kernelExecutionState = null, isReachable = false)
        }
        runCatching {
            // 1. Touch /api/sessions so Colab runtime proxy observes active client HTTP traffic
            val sessionsReq = Request.Builder()
                .url("$base/api/sessions")
                .get()
                .build()
            val sessionsCode = client.newCall(sessionsReq).execute().use { it.code }
            if (sessionsCode !in 200..299 || kernelId.isNullOrBlank()) {
                return@runCatching RuntimeProxyPingResult(
                    httpCode = sessionsCode,
                    kernelExecutionState = null,
                    isReachable = sessionsCode in 200..299
                )
            }
            // 2. Also query /api/kernels/{id} to read live kernel execution_state
            val kernelReq = Request.Builder()
                .url("$base/api/kernels/$kernelId")
                .get()
                .build()
            client.newCall(kernelReq).execute().use { resp ->
                val state = if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    runCatching {
                        JSONObject(body).optString("execution_state").takeIf { it.isNotBlank() }
                    }.getOrNull()
                } else {
                    null
                }
                RuntimeProxyPingResult(
                    httpCode = resp.code,
                    kernelExecutionState = state,
                    isReachable = resp.isSuccessful
                )
            }
        }.getOrElse {
            RuntimeProxyPingResult(httpCode = 0, kernelExecutionState = null, isReachable = false)
        }
    }

    suspend fun getKernelExecutionState(kernelId: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val req = Request.Builder()
                .url("$base/api/kernels/$kernelId")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty()
                JSONObject(body).optString("execution_state").takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    suspend fun reconnectKernelWithBackoff(kernelId: String, maxAttempts: Int = 8): Boolean {
        if (currentKernelId == kernelId && kernelSocket != null && isSocketOpen) {
            _isKernelReconnecting.value = false
            return true
        }
        _isKernelReconnecting.value = true
        return try {
            for (attempt in 0 until maxAttempts) {
                if (proxyBaseUrl.isBlank()) return false
                val delayMs = when (attempt) {
                    0 -> 800L
                    1 -> 1500L
                    2 -> 2500L
                    else -> 4000L
                }
                delay(delayMs)
                if (proxyBaseUrl.isBlank()) return false
                val ok = runCatching {
                    ensureKernelConnected(kernelId)
                    true
                }.getOrDefault(false)
                if (ok) return true
            }
            false
        } finally {
            _isKernelReconnecting.value = false
        }
    }

    suspend fun interruptKernel(kernelId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val req = Request.Builder()
                .url("$base/api/kernels/$kernelId/interrupt")
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Interrupt kernel failed (${resp.code})")
                }
            }
        }
    }

    suspend fun restartKernel(kernelId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val req = Request.Builder()
                .url("$base/api/kernels/$kernelId/restart")
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Restart kernel failed (${resp.code})")
                }
            }
            wsMutex.withLock {
                isSocketOpen = false
                kernelSocket?.close(1000, "Kernel restarted")
                kernelSocket = null
                openDeferred = null
            }
            ensureKernelConnected(kernelId)
        }
    }

    suspend fun listFiles(path: String): Result<List<RemoteFileItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val clean = encodePath(path)
            val req = Request.Builder()
                .url("$base/api/contents/$clean")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("List files failed (${resp.code}): ${body.take(160)}")
                }
                val json = JSONObject(body)
                val arr = json.optJSONArray("content") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        add(
                            RemoteFileItem(
                                name = obj.optString("name"),
                                path = stripContentPrefix(obj.optString("path")),
                                type = obj.optString("type", "file"),
                                sizeBytes = if (obj.isNull("size")) null else obj.optLong("size"),
                                lastModified = obj.optString("last_modified").takeIf { it.isNotBlank() }
                            )
                        )
                    }
                }.sortedWith(compareBy<RemoteFileItem> { it.type != "directory" }.thenBy { it.name.lowercase() })
            }
        }
    }

    suspend fun readFile(path: String): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val clean = encodePath(path)
            val req = Request.Builder()
                .url("$base/api/contents/$clean?content=1")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Read file failed (${resp.code}): ${body.take(160)}")
                }
                val json = JSONObject(body)
                val format = json.optString("format", "text")
                val rawContent = json.opt("content")
                val content = when (rawContent) {
                    is JSONObject -> rawContent.toString(2)
                    else -> rawContent?.toString().orEmpty()
                }
                content to format
            }
        }
    }

    suspend fun downloadFileToFile(
        remotePath: String,
        destinationFile: File,
        expectedSizeBytes: Long = -1L,
        resumeOffsetBytes: Long = 0L,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val clean = encodePath(remotePath)
            destinationFile.parentFile?.mkdirs()

            // Primary path: Jupyter raw file download stream (zero Base64 bloat
            // for large checkpoints/datasets). Honors Range resume when the
            // server supports it (206 + append); restarts from scratch when
            // the server ignores Range (200) or rejects it (416).
            suspend fun streamOnce(resumeFrom: Long): Long? {
                val builder = Request.Builder()
                    .url("$base/files/$clean?download=1")
                    .header("Accept", "*/*")
                if (resumeFrom > 0L) builder.header("Range", "bytes=$resumeFrom-")
                val streamReq = builder.get().build()
                downloadClient.newCall(streamReq).execute().use { resp ->
                    if (resp.code == 416 && resumeFrom > 0L) return null
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    val isUnexpectedHtmlLogin = contentType.contains("text/html") &&
                        !remotePath.endsWith(".html", ignoreCase = true) &&
                        !remotePath.endsWith(".htm", ignoreCase = true)
                    if (!resp.isSuccessful || resp.body == null || isUnexpectedHtmlLogin) return null
                    val body = resp.body!!
                    val appending = resp.code == 206 && resumeFrom > 0L
                    val rangeTotal = resp.header("Content-Range")
                        ?.substringAfterLast("/")
                        ?.trim()
                        ?.toLongOrNull()
                        ?.takeIf { it > 0L }
                    val total = when {
                        rangeTotal != null -> rangeTotal
                        appending -> (body.contentLength().takeIf { it > 0L } ?: 0L) + resumeFrom
                        else -> body.contentLength().takeIf { it > 0L } ?: expectedSizeBytes
                    }
                    var downloaded = if (appending) resumeFrom else 0L
                    val buffer = ByteArray(64 * 1024)
                    FileOutputStream(destinationFile, appending).use { out ->
                        body.byteStream().use { input ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read == -1) break
                                out.write(buffer, 0, read)
                                downloaded += read
                                onProgress(downloaded, total)
                            }
                        }
                        out.flush()
                    }
                    return downloaded
                }
            }

            val startOffset = resumeOffsetBytes.coerceAtLeast(0L)
            var streamedBytes = streamOnce(startOffset)
            if (streamedBytes == null && startOffset > 0L) {
                // Server rejected the Range (416): restart from scratch.
                streamedBytes = streamOnce(0L)
            }

            if (streamedBytes != null) {
                return@runCatching streamedBytes
            }

            // Fallback path: Jupyter Contents API (?content=1) for virtual/mount endpoints
            val contentsReq = Request.Builder()
                .url("$base/api/contents/$clean?content=1")
                .get()
                .build()
            downloadClient.newCall(contentsReq).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Download failed (${resp.code}): ${rawBody.take(160)}")
                }
                val json = JSONObject(rawBody)
                val type = json.optString("type", "file")
                if (type == "directory") {
                    throw IOException("Cannot download a directory directly. Open the folder to download files inside it.")
                }
                val format = json.optString("format", "text")
                val rawContent = json.opt("content")
                val bytes: ByteArray = when {
                    format == "base64" -> Base64.decode(rawContent?.toString().orEmpty(), Base64.DEFAULT)
                    rawContent is JSONObject -> rawContent.toString(2).toByteArray(Charsets.UTF_8)
                    else -> rawContent?.toString().orEmpty().toByteArray(Charsets.UTF_8)
                }
                coroutineContext.ensureActive()
                destinationFile.writeBytes(bytes)
                val size = bytes.size.toLong()
                onProgress(size, size)
                size
            }
        }
    }

    suspend fun writeFile(
        path: String,
        content: String,
        isBase64: Boolean = false,
        type: String = "file"
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val clean = encodePath(path)
            val payload = JSONObject().apply {
                put("type", type)
                put("format", if (isBase64) "base64" else "text")
                put("content", if (type == "notebook" && !isBase64) JSONObject(content) else content)
            }
            val req = Request.Builder()
                .url("$base/api/contents/$clean")
                .put(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Write file failed (${resp.code}): ${body.take(160)}")
                }
            }
        }
    }

    suspend fun deleteFile(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val clean = encodePath(path)
            val req = Request.Builder()
                .url("$base/api/contents/$clean")
                .delete()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 404) {
                    throw IOException("Delete file failed (${resp.code})")
                }
            }
        }
    }

    /** Metadata only (no content) — used for properties, existence checks, copy targets. */
    suspend fun getFileInfo(path: String): Result<RemoteFileItem> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val clean = encodePath(path.trim('/'))
            val req = Request.Builder()
                .url("$base/api/contents/$clean")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("File info failed (${resp.code}): ${body.take(160)}")
                }
                val json = JSONObject(body)
                RemoteFileItem(
                    name = json.optString("name"),
                    path = stripContentPrefix(json.optString("path")),
                    type = json.optString("type", "file"),
                    sizeBytes = if (json.isNull("size")) null else json.optLong("size"),
                    lastModified = json.optString("last_modified").takeIf { it.isNotBlank() }
                )
            }
        }
    }

    suspend fun createDirectory(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val clean = encodePath(path.trim('/'))
            val payload = JSONObject().apply { put("type", "directory") }
            val req = Request.Builder()
                .url("$base/api/contents/$clean")
                .put(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                // 409 = already exists — treat as success so "New folder" is idempotent.
                if (!resp.isSuccessful && resp.code != 409) {
                    throw IOException(
                        "Create folder failed (${resp.code}): ${resp.body?.string().orEmpty().take(160)}"
                    )
                }
            }
        }
    }

    /** Rename / move via Contents API PATCH {"path": newPath}. */
    suspend fun renameFile(oldPath: String, newPath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val clean = encodePath(oldPath.trim('/'))
            val payload = JSONObject().apply { put("path", newPath.trim('/')) }
            val req = Request.Builder()
                .url("$base/api/contents/$clean")
                .patch(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException(
                        "Rename failed (${resp.code}): ${resp.body?.string().orEmpty().take(160)}"
                    )
                }
            }
        }
    }

    /**
     * Copy a file or folder. Files go through the Contents API (read + write,
     * base64-aware); folders use a terminal `cp -r` and are verified afterwards.
     */
    suspend fun copyFile(srcPath: String, destPath: String): Result<Unit> = withContext(Dispatchers.IO) {
        val src = srcPath.trim('/')
        val dst = destPath.trim('/')
        runCatching {
            val info = getFileInfo(src).getOrElse {
                throw IOException("Source not found: $src")
            }
            if (info.type == "directory") {
                val cmd = "cp -r -- ${shellQuote("/content/$src")} ${shellQuote("/content/$dst")}"
                runTerminalCommand(cmd).getOrThrow()
                if (getFileInfo(dst).isFailure) {
                    throw IOException("Copying folder failed — destination was not created")
                }
            } else {
                val (content, format) = readFile(src).getOrThrow()
                val writeRes = writeFile(dst, content, isBase64 = format == "base64", type = "file")
                if (writeRes.isFailure) {
                    val cmd = "cp -- ${shellQuote("/content/$src")} ${shellQuote("/content/$dst")}"
                    runTerminalCommand(cmd).getOrThrow()
                    if (getFileInfo(dst).isFailure) {
                        throw IOException("Copy failed: ${writeRes.exceptionOrNull()?.message ?: "unknown error"}")
                    }
                }
            }
        }
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    suspend fun ensureInteractiveTerminalConnected(rows: Int = 32, cols: Int = 64): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = requireBaseUrl()
                if (isTerminalOpen && terminalSocket != null && !currentTermName.isNullOrBlank()) {
                    return@runCatching currentTermName!!
                }

                _terminalConnectionStatus.value = TerminalConnectionStatus.Connecting
                val termName = currentTermName?.takeIf { it.isNotBlank() } ?: createColabTerminal(base)

                val deferredToAwait: CompletableDeferred<Unit> = termWsMutex.withLock {
                    if (isTerminalOpen && terminalSocket != null && currentTermName == termName) {
                        return@withLock CompletableDeferred(Unit)
                    }
                    terminalOpenDeferred?.takeIf { currentTermName == termName && !it.isCompleted }?.let {
                        return@withLock it
                    }
                    isTerminalOpen = false
                    terminalSocket?.close(1000, "Reconnecting terminal")
                    terminalSocket = null
                    currentTermName = termName
                    val fresh = CompletableDeferred<Unit>()
                    terminalOpenDeferred = fresh
                    openTerminalSocketInternal(base, termName, includeColabOrigin = false, rows = rows, cols = cols, deferred = fresh)
                    fresh
                }

                try {
                    withTimeout(12_000L) { deferredToAwait.await() }
                } catch (firstErr: Throwable) {
                    val retryDeferred = termWsMutex.withLock {
                        if (isTerminalOpen && terminalSocket != null && currentTermName == termName) {
                            return@withLock CompletableDeferred(Unit)
                        }
                        isTerminalOpen = false
                        terminalSocket?.close(1000, "Retry with Colab origin")
                        terminalSocket = null
                        val fresh = CompletableDeferred<Unit>()
                        terminalOpenDeferred = fresh
                        openTerminalSocketInternal(base, termName, includeColabOrigin = true, rows = rows, cols = cols, deferred = fresh)
                        fresh
                    }
                    try {
                        withTimeout(12_000L) { retryDeferred.await() }
                    } catch (secondErr: Throwable) {
                        val msg = secondErr.message ?: firstErr.message ?: "Unable to connect Colab PTY"
                        _terminalConnectionStatus.value = TerminalConnectionStatus.Error(msg)
                        throw IOException(msg)
                    }
                }
                termName
            }.onFailure { err ->
                _terminalConnectionStatus.value = TerminalConnectionStatus.Error(err.message ?: "PTY error")
            }
        }

    fun sendInteractiveTerminalInput(rawInput: String): Boolean {
        val ws = terminalSocket?.takeIf { isTerminalOpen } ?: return false
        val frame = JSONArray().apply {
            put("stdin")
            put(rawInput)
        }
        return ws.send(frame.toString())
    }

    fun resizeInteractiveTerminal(rows: Int, cols: Int) {
        val ws = terminalSocket?.takeIf { isTerminalOpen } ?: return
        val safeRows = rows.coerceIn(10, 120)
        val safeCols = cols.coerceIn(24, 240)
        val frame = JSONArray().apply {
            put("set_size")
            put(safeRows)
            put(safeCols)
            put(0)
            put(0)
        }
        ws.send(frame.toString())
    }

    suspend fun restartInteractiveTerminal(rows: Int = 32, cols: Int = 64): Result<String> =
        withContext(Dispatchers.IO) {
            val base = proxyBaseUrl
            val oldName = currentTermName
            termWsMutex.withLock {
                isTerminalOpen = false
                terminalSocket?.close(1000, "Restart terminal")
                terminalSocket = null
                currentTermName = null
                terminalOpenDeferred?.cancel()
                terminalOpenDeferred = null
            }
            if (base.isNotBlank() && !oldName.isNullOrBlank()) {
                runCatching { deleteColabTerminal(base, oldName) }
            }
            _terminalConnectionStatus.value = TerminalConnectionStatus.Disconnected
            ensureInteractiveTerminalConnected(rows, cols)
        }

    private fun createColabTerminal(base: String): String {
        val termReq = Request.Builder()
            .url("$base/api/terminals")
            .post("{}".toRequestBody(JSON_MEDIA))
            .build()
        return client.newCall(termReq).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("Terminal session failed (${resp.code}): ${body.take(160)}")
            }
            JSONObject(body).getString("name")
        }
    }

    private fun deleteColabTerminal(base: String, termName: String) {
        val delReq = Request.Builder()
            .url("$base/api/terminals/${URLEncoder.encode(termName, "UTF-8")}")
            .delete()
            .build()
        client.newCall(delReq).execute().close()
    }

    private fun openTerminalSocketInternal(
        base: String,
        termName: String,
        includeColabOrigin: Boolean,
        rows: Int,
        cols: Int,
        deferred: CompletableDeferred<Unit>
    ) {
        val wsBase = base.replaceFirst("^https://".toRegex(), "wss://")
            .replaceFirst("^http://".toRegex(), "ws://")
        val tokenQuery = if (proxyToken.isNotBlank()) {
            "?colab-runtime-proxy-token=${URLEncoder.encode(proxyToken, "UTF-8")}"
        } else {
            ""
        }
        val wsUrl = "$wsBase/terminals/websocket/${URLEncoder.encode(termName, "UTF-8")}$tokenQuery"
        val reqBuilder = Request.Builder().url(wsUrl)
        if (includeColabOrigin) {
            reqBuilder.header("Origin", "https://colab.research.google.com")
        }

        terminalSocket = wsClient.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (terminalOpenDeferred === deferred || terminalSocket === webSocket) {
                    terminalSocket = webSocket
                    isTerminalOpen = true
                    _terminalConnectionStatus.value = TerminalConnectionStatus.Connected(termName)
                    resizeInteractiveTerminal(rows, cols)
                    deferred.complete(Unit)
                } else {
                    webSocket.close(1000, "Superseded terminal socket")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (terminalSocket !== webSocket && terminalOpenDeferred !== deferred) return
                runCatching {
                    val arr = JSONArray(text)
                    when (arr.optString(0)) {
                        "stdout" -> {
                            val chunk = arr.optString(1)
                            if (chunk.isNotEmpty()) {
                                _terminalOutputChunks.tryEmit(chunk)
                            }
                        }
                        "disconnect" -> {
                            isTerminalOpen = false
                            terminalSocket = null
                            _terminalConnectionStatus.value = TerminalConnectionStatus.Disconnected
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val codeInfo = response?.let { "HTTP ${it.code} ${it.message}".trim() }
                val errMsg = listOfNotNull(codeInfo, t.message).joinToString(": ")
                    .ifBlank { "Terminal WebSocket failed" }
                if (terminalSocket === webSocket || terminalOpenDeferred === deferred) {
                    isTerminalOpen = false
                    terminalSocket = null
                    _terminalConnectionStatus.value = TerminalConnectionStatus.Error(errMsg)
                }
                deferred.completeExceptionally(IOException(errMsg, t))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (terminalSocket === webSocket || terminalOpenDeferred === deferred) {
                    isTerminalOpen = false
                    terminalSocket = null
                    _terminalConnectionStatus.value = TerminalConnectionStatus.Disconnected
                }
                if (code != 1000) {
                    deferred.completeExceptionally(IOException("Terminal closed ($code)"))
                }
            }
        })
    }

    suspend fun runTerminalCommand(command: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val termName = createColabTerminal(base)
            try {
                val wsBase = base.replaceFirst("^https://".toRegex(), "wss://")
                    .replaceFirst("^http://".toRegex(), "ws://")
                val tokenQuery = if (proxyToken.isNotBlank()) {
                    "?colab-runtime-proxy-token=${URLEncoder.encode(proxyToken, "UTF-8")}"
                } else {
                    ""
                }
                val wsUrl = "$wsBase/terminals/websocket/${URLEncoder.encode(termName, "UTF-8")}$tokenQuery"

                val rawOutput = StringBuilder()
                val done = CompletableDeferred<Unit>()
                val mPrefix = "__CMCP_"
                val mSuffix = UUID.randomUUID().toString().take(8) + "__"
                val fullMarker = mPrefix + mSuffix
                // Assemble marker via printf args so the echoed command line does NOT contain fullMarker
                val shellLine = "$command; printf '\\n%s%s\\n' '$mPrefix' '$mSuffix'\n"

                val ws = wsClient.newWebSocket(
                    Request.Builder()
                        .url(wsUrl)
                        .header("Origin", "https://colab.research.google.com")
                        .build(),
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            val cmdFrame = JSONArray().apply {
                                put("stdin")
                                put(shellLine)
                            }
                            webSocket.send(cmdFrame.toString())
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            runCatching {
                                val arr = JSONArray(text)
                                if (arr.optString(0) == "stdout") {
                                    val chunk = arr.optString(1)
                                    synchronized(rawOutput) {
                                        rawOutput.append(chunk)
                                        if (rawOutput.indexOf(fullMarker) >= 0 && !done.isCompleted) {
                                            done.complete(Unit)
                                        }
                                    }
                                }
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            if (!done.isCompleted) done.completeExceptionally(t)
                        }
                    }
                )

                withTimeoutOrNull(45_000L) { done.await() }
                ws.close(1000, "Done")

                val clean = synchronized(rawOutput) {
                    rawOutput.toString()
                        .replace(TERMINAL_ANSI_REGEX, "")
                        .replace("\r", "")
                }
                val markerIdx = clean.indexOf(fullMarker)
                val beforeMarker = if (markerIdx >= 0) clean.substring(0, markerIdx) else clean
                val echoMarkerIdx = beforeMarker.indexOf(mSuffix)
                val bodyOnly = if (echoMarkerIdx >= 0) {
                    val afterEchoNl = beforeMarker.indexOf('\n', echoMarkerIdx)
                    if (afterEchoNl >= 0) beforeMarker.substring(afterEchoNl + 1) else ""
                } else {
                    beforeMarker
                }
                bodyOnly.trim()
            } finally {
                runCatching { deleteColabTerminal(base, termName) }
            }
        }
    }

    fun disconnect() {
        _isKernelReconnecting.value = false
        isSocketOpen = false
        kernelSocket?.close(1000, "Runtime disconnected")
        kernelSocket = null
        currentKernelId = null
        openDeferred?.cancel()
        openDeferred = null

        isTerminalOpen = false
        terminalSocket?.close(1000, "Runtime disconnected")
        terminalSocket = null
        currentTermName = null
        terminalOpenDeferred?.cancel()
        terminalOpenDeferred = null
        _terminalConnectionStatus.value = TerminalConnectionStatus.Disconnected

        proxyBaseUrl = ""
        proxyToken = ""
        lastInputRequestHeader = null
    }

    private fun parseJupyterFrame(raw: String) {
        runCatching {
            val json = JSONObject(raw)
            val channel = json.optString("channel")
            val msgType = json.optJSONObject("header")?.optString("msg_type")
                ?: json.optString("msg_type")
            val parentMsgId = json.optJSONObject("parent_header")?.optString("msg_id").orEmpty()
            val content = json.optJSONObject("content") ?: JSONObject()

            if (channel == "shell" && msgType == "execute_reply") {
                val tbArr = content.optJSONArray("traceback") ?: JSONArray()
                val tb = List(tbArr.length()) { idx ->
                    tbArr.optString(idx).replace(Regex("""\u001B\[[0-9;]*[a-zA-Z]"""), "")
                }
                val execCount = if (content.isNull("execution_count")) null else content.optInt("execution_count")
                _iopubEvents.tryEmit(
                    JupyterIopubEvent.ExecuteReply(
                        parentMsgId = parentMsgId,
                        status = content.optString("status", "ok"),
                        executionCount = execCount,
                        ename = content.optString("ename").takeIf { it.isNotBlank() },
                        evalue = content.optString("evalue").takeIf { it.isNotBlank() },
                        traceback = tb
                    )
                )
                return
            }

            if (msgType == "input_request") {
                lastInputRequestHeader = json.optJSONObject("header")
                val prompt = content.optString("prompt", "")
                val password = content.optBoolean("password", false)
                _iopubEvents.tryEmit(
                    JupyterIopubEvent.InputRequest(
                        parentMsgId = parentMsgId,
                        prompt = prompt,
                        password = password
                    )
                )
                return
            }

            if (msgType == "colab_request") {
                val metadata = json.optJSONObject("metadata") ?: JSONObject()
                val headerObj = json.optJSONObject("header") ?: JSONObject()
                val colabMsgId = when {
                    metadata.has("colab_msg_id") -> metadata.optInt("colab_msg_id", 0)
                    content.has("colab_msg_id") -> content.optInt("colab_msg_id", 0)
                    else -> 0
                }
                val requestType = metadata.optString("colab_request_type")
                    .ifBlank { content.optString("request_type") }
                    .ifBlank { content.optString("type") }
                val requestPayload = content.optJSONObject("request") ?: content
                _iopubEvents.tryEmit(
                    JupyterIopubEvent.ColabRequest(
                        parentMsgId = parentMsgId,
                        header = headerObj,
                        colabMsgId = colabMsgId,
                        requestType = requestType,
                        requestPayload = requestPayload
                    )
                )
                return
            }

            if (channel.isNotBlank() && channel != "iopub") return

            when (msgType) {
                "status" -> {
                    val state = content.optString("execution_state", "idle")
                    _iopubEvents.tryEmit(JupyterIopubEvent.KernelStatus(parentMsgId, state))
                }
                "execute_input" -> {
                    val count = content.optInt("execution_count", 0)
                    _iopubEvents.tryEmit(JupyterIopubEvent.ExecuteInput(parentMsgId, count))
                }
                "stream" -> {
                    val name = content.optString("name", "stdout")
                    val text = content.optString("text", "")
                    _iopubEvents.tryEmit(
                        JupyterIopubEvent.Output(
                            parentMsgId,
                            CellOutput.Stream(name = name, text = text)
                        )
                    )
                }
                "execute_result", "display_data", "update_display_data" -> {
                    val data = content.optJSONObject("data") ?: JSONObject()
                    val execCount = if (content.isNull("execution_count")) null else content.optInt("execution_count")
                    val rawDisplayId = content.optJSONObject("transient")
                        ?.optString("display_id")
                        ?.takeIf { it.isNotBlank() }
                    val widgetModelId = data.optJSONObject("application/vnd.jupyter.widget-view+json")
                        ?.optString("model_id")
                        ?.takeIf { it.isNotBlank() }
                    val displayId = rawDisplayId ?: widgetModelId?.let { "ipywidget:$it" }
                    val isUpdate = msgType == "update_display_data"
                    when {
                        data.has("image/png") -> _iopubEvents.tryEmit(
                            JupyterIopubEvent.Output(
                                parentMsgId = parentMsgId,
                                output = CellOutput.ImageOutput(
                                    mimeType = "image/png",
                                    base64Data = data.optString("image/png"),
                                    displayId = displayId
                                ),
                                isUpdate = isUpdate
                            )
                        )
                        data.has("image/jpeg") -> _iopubEvents.tryEmit(
                            JupyterIopubEvent.Output(
                                parentMsgId = parentMsgId,
                                output = CellOutput.ImageOutput(
                                    mimeType = "image/jpeg",
                                    base64Data = data.optString("image/jpeg"),
                                    displayId = displayId
                                ),
                                isUpdate = isUpdate
                            )
                        )
                        data.has("text/html") -> _iopubEvents.tryEmit(
                            JupyterIopubEvent.Output(
                                parentMsgId = parentMsgId,
                                output = CellOutput.HtmlOutput(
                                    html = data.optString("text/html"),
                                    displayId = displayId
                                ),
                                isUpdate = isUpdate
                            )
                        )
                        data.has("text/plain") -> _iopubEvents.tryEmit(
                            JupyterIopubEvent.Output(
                                parentMsgId = parentMsgId,
                                output = CellOutput.TextResult(
                                    text = data.optString("text/plain"),
                                    executionCount = execCount,
                                    displayId = displayId
                                ),
                                isUpdate = isUpdate
                            )
                        )
                        widgetModelId != null -> _iopubEvents.tryEmit(
                            JupyterIopubEvent.Output(
                                parentMsgId = parentMsgId,
                                output = CellOutput.TextResult(
                                    text = "",
                                    executionCount = execCount,
                                    displayId = displayId
                                ),
                                isUpdate = isUpdate
                            )
                        )
                    }
                }
                "comm_open" -> {
                    val commId = content.optString("comm_id")
                    if (commId.isNotBlank()) {
                        _iopubEvents.tryEmit(
                            JupyterIopubEvent.CommOpen(
                                parentMsgId = parentMsgId,
                                commId = commId,
                                targetName = content.optString("target_name"),
                                data = content.optJSONObject("data") ?: JSONObject()
                            )
                        )
                    }
                }
                "comm_msg" -> {
                    val commId = content.optString("comm_id")
                    if (commId.isNotBlank()) {
                        _iopubEvents.tryEmit(
                            JupyterIopubEvent.CommMsg(
                                parentMsgId = parentMsgId,
                                commId = commId,
                                data = content.optJSONObject("data") ?: JSONObject()
                            )
                        )
                    }
                }
                "comm_close" -> {
                    val commId = content.optString("comm_id")
                    if (commId.isNotBlank()) {
                        _iopubEvents.tryEmit(
                            JupyterIopubEvent.CommClose(
                                parentMsgId = parentMsgId,
                                commId = commId
                            )
                        )
                    }
                }
                "error" -> {
                    val tbArr = content.optJSONArray("traceback") ?: JSONArray()
                    val tb = List(tbArr.length()) { idx ->
                        tbArr.optString(idx).replace(Regex("""\u001B\[[0-9;]*[a-zA-Z]"""), "")
                    }
                    _iopubEvents.tryEmit(
                        JupyterIopubEvent.Output(
                            parentMsgId,
                            CellOutput.ErrorOutput(
                                ename = content.optString("ename", "Error"),
                                evalue = content.optString("evalue", ""),
                                traceback = tb
                            )
                        )
                    )
                }
                "clear_output" -> {
                    _iopubEvents.tryEmit(
                        JupyterIopubEvent.ClearOutput(
                            parentMsgId,
                            wait = content.optBoolean("wait", false)
                        )
                    )
                }
            }
        }
    }

    private fun decodeBinaryJupyterFrame(bytes: okio.ByteString): String? {
        val raw = bytes.toByteArray()
        if (raw.isEmpty()) return null
        if (raw[0] == '{'.code.toByte()) {
            return String(raw, Charsets.UTF_8)
        }
        if (raw.size < 8) return null
        fun readUInt32Be(offset: Int): Int {
            return ((raw[offset].toInt() and 0xFF) shl 24) or
                ((raw[offset + 1].toInt() and 0xFF) shl 16) or
                ((raw[offset + 2].toInt() and 0xFF) shl 8) or
                (raw[offset + 3].toInt() and 0xFF)
        }
        val nParts = readUInt32Be(0)
        if (nParts !in 1..64 || raw.size < 4 * (nParts + 1)) return null
        val jsonStart = readUInt32Be(4)
        val jsonEnd = if (nParts >= 2) readUInt32Be(8) else raw.size
        if (jsonStart < 4 * (nParts + 1) || jsonStart >= jsonEnd || jsonEnd > raw.size) return null
        return String(raw, jsonStart, jsonEnd - jsonStart, Charsets.UTF_8)
    }

    private fun utcIsoTimestamp(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    private fun requireBaseUrl(): String {
        val url = proxyBaseUrl
        if (url.isBlank()) throw IOException("No active Jupyter runtime proxy URL")
        return url
    }

    /**
     * True when this Jupyter server is rooted at the filesystem `/`, so the
     * contents API addresses `/content/...` as `content/...`. The app works
     * with `/content`-relative paths internally; when rooted, outgoing paths
     * get the `content/` prefix and incoming item paths have it stripped, so
     * the file manager always enters at `/content`.
     */
    @Volatile
    private var filesystemRooted: Boolean = false

    fun markFilesystemRooted() {
        filesystemRooted = true
    }

    private fun stripContentPrefix(rawPath: String): String {
        if (!filesystemRooted) return rawPath
        val trimmed = rawPath.trimStart('/')
        val stripped = trimmed.removePrefix("content/")
        return if (stripped == "content") "" else stripped
    }

    private fun encodePath(path: String): String {
        val trimmed = path.trim().trimStart('/').trimEnd('/')
        val segments = mutableListOf<String>()
        if (filesystemRooted) segments.add("content")
        if (trimmed.isNotEmpty()) segments.addAll(trimmed.split("/").filter { it.isNotEmpty() })
        if (segments.isEmpty()) return ""
        return segments.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    }
}
