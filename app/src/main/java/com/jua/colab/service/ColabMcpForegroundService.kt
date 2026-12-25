package com.jua.colab.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jua.colab.ColabMcpApplication
import com.jua.colab.MainActivity
import com.jua.colab.R
import com.jua.colab.domain.model.CellExecState
import com.jua.colab.domain.model.DownloadStatus
import com.jua.colab.domain.model.DownloadTask
import com.jua.colab.domain.model.McpServerState
import com.jua.colab.domain.model.RuntimeSessionState
import com.jua.colab.domain.model.TunnelState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

class ColabMcpForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "colab_mcp_bridge_channel"
        private const val DOWNLOAD_CHANNEL_ID = "colab_mcp_downloads_channel"
        private const val NOTIFICATION_ID = 8765
        private const val DOWNLOAD_NOTIFICATION_ID = 8766

        const val ACTION_START = "com.jua.colab.action.START_MCP_BRIDGE"
        const val ACTION_START_VM_KEEPALIVE = "com.jua.colab.action.START_VM_KEEPALIVE"
        const val ACTION_START_DOWNLOADS = "com.jua.colab.action.START_DOWNLOADS"
        const val ACTION_CANCEL_DOWNLOADS = "com.jua.colab.action.CANCEL_DOWNLOADS"
        const val ACTION_STOP = "com.jua.colab.action.STOP_MCP_BRIDGE"
        const val ACTION_RESTART_TUNNEL = "com.jua.colab.action.RESTART_TUNNEL"
        const val ACTION_ENABLE_TUNNEL = "com.jua.colab.action.ENABLE_TUNNEL"
        const val ACTION_DISABLE_TUNNEL = "com.jua.colab.action.DISABLE_TUNNEL"
        const val ACTION_COPY_URL_TOKEN = "com.jua.colab.action.COPY_URL_TOKEN"

        fun startService(context: Context) {
            val intent = Intent(context, ColabMcpForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startVmKeepAlive(context: Context) {
            val intent = Intent(context, ColabMcpForegroundService::class.java).apply {
                action = ACTION_START_VM_KEEPALIVE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startDownloadKeepAlive(context: Context) {
            val intent = Intent(context, ColabMcpForegroundService::class.java).apply {
                action = ACTION_START_DOWNLOADS
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopService(context: Context) {
            val intent = Intent(context, ColabMcpForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app by lazy { application as ColabMcpApplication }
    @Volatile
    private var mcpBridgeRequested = false
    @Volatile
    private var sawActiveVm = false
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var sawActiveDownloads = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        observeStatesForNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                mcpBridgeRequested = false
                app.fileDownloadManager.cancelAllActiveDownloads()
                app.tunnelManager.stop()
                app.mcpServer.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_DOWNLOADS -> {
                app.fileDownloadManager.cancelAllActiveDownloads()
            }
            ACTION_RESTART_TUNNEL -> {
                serviceScope.launch {
                    val prefs = app.preferencesRepository.preferencesFlow.first()
                    if (prefs.mcpTunnelEnabled) {
                        app.tunnelManager.restart(prefs.mcpPort)
                    } else {
                        app.tunnelManager.stop()
                    }
                }
            }
            ACTION_ENABLE_TUNNEL -> {
                serviceScope.launch {
                    val prefs = app.preferencesRepository.preferencesFlow.first()
                    if (app.workspaceEngine.mcpServerState.value is McpServerState.Running) {
                        app.tunnelManager.start(prefs.mcpPort)
                    }
                }
            }
            ACTION_DISABLE_TUNNEL -> {
                app.tunnelManager.stop()
            }
            ACTION_COPY_URL_TOKEN -> {
                copyEndpointAndToken()
            }
            ACTION_START_DOWNLOADS -> {
                sawActiveDownloads = true
                startInForeground(
                    buildNotification(
                        title = "Colab MCP • Downloading files",
                        body = "Background file transfer active",
                        includeMcpActions = mcpBridgeRequested
                    )
                )
            }
            ACTION_START_VM_KEEPALIVE -> {
                sawActiveVm = app.sessionManager.hasAnyActiveVm.value
                startInForeground(
                    buildNotification(
                        title = "Colab VM Active",
                        body = "Keeping Colab VM runtime & execution alive in background",
                        includeMcpActions = mcpBridgeRequested
                    )
                )
            }
            else -> {
                mcpBridgeRequested = true
                startInForeground(
                    buildNotification(
                        title = "Colab MCP Active • Idle",
                        body = "Starting embedded MCP server...",
                        includeMcpActions = true
                    )
                )
                serviceScope.launch {
                    val prefs = app.preferencesRepository.preferencesFlow.first()
                    app.mcpServer.start(prefs.mcpPort)
                    if (prefs.mcpTunnelEnabled) {
                        app.tunnelManager.start(prefs.mcpPort)
                    } else {
                        app.tunnelManager.stop()
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        mcpBridgeRequested = false
        app.tunnelManager.stop()
        app.mcpServer.stop()
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun observeStatesForNotification() {
        serviceScope.launch {
            val activeRuntimeFlow = app.sessionManager.activeSession.flatMapLatest { it.engine.runtimeState }
            val activeNotebookFlow = app.sessionManager.activeSession.flatMapLatest { it.engine.notebook }
            val activeMcpFlow = app.sessionManager.activeSession.flatMapLatest { it.engine.mcpServerState }
            val activeTunnelFlow = app.sessionManager.activeSession.flatMapLatest { it.engine.tunnelState }
            val activeDownloadsFlow = app.sessionManager.activeSession.flatMapLatest { it.downloadManager.downloads }

            combine(
                activeRuntimeFlow,
                activeNotebookFlow,
                activeMcpFlow,
                activeTunnelFlow,
                activeDownloadsFlow
            ) { rt, notebook, mcp, tunnel, downloads ->
                val allSessions = app.sessionManager.allSessions()
                val connectedVmCount = allSessions.count { it.engine.runtimeState.value is RuntimeSessionState.Connected }
                val anyVmActive = allSessions.any { it.engine.runtimeState.value !is RuntimeSessionState.Disconnected }
                val totalRunningCount = allSessions.sumOf { s ->
                    s.engine.notebook.value.cells.count {
                        it.state == CellExecState.RUNNING || it.state == CellExecState.QUEUED
                    }
                }
                val runningCount = totalRunningCount
                val activeDownloads = downloads.filter {
                    it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING
                }

                updateDownloadProgressNotification(downloads, activeDownloads)

                if (connectedVmCount > 0 || anyVmActive || runningCount > 0 || activeDownloads.isNotEmpty()) {
                    if (wakeLock?.isHeld != true) {
                        runCatching {
                            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ColabMcp::ModelTrainingWakeLock").apply {
                                setReferenceCounted(false)
                                acquire(24 * 60 * 60_000L) // Safe up to 24 hours of training / transfers
                            }
                        }
                    }
                } else {
                    runCatching {
                        if (wakeLock?.isHeld == true) wakeLock?.release()
                    }
                }

                if (anyVmActive || runningCount > 0) {
                    sawActiveVm = true
                }
                if (activeDownloads.isNotEmpty()) {
                    sawActiveDownloads = true
                }

                // Auto-stop keepalive cleanly once ALL VMs disconnect, downloads finish, and MCP Bridge is off
                if (!mcpBridgeRequested &&
                    (sawActiveVm || sawActiveDownloads) &&
                    !anyVmActive &&
                    runningCount == 0 &&
                    activeDownloads.isEmpty() &&
                    mcp is McpServerState.Stopped
                ) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@combine null
                }

                val rtLabel = when {
                    connectedVmCount > 1 -> "$connectedVmCount VMs"
                    rt is RuntimeSessionState.Connected -> rt.runtime.label
                    rt is RuntimeSessionState.Provisioning -> "Provisioning ${rt.accelerator}"
                    rt is RuntimeSessionState.Error -> "Runtime Error"
                    anyVmActive -> "1 VM Active"
                    else -> "Idle"
                }
                val title = when {
                    activeDownloads.isNotEmpty() && runningCount == 0 && mcp !is McpServerState.Running ->
                        "Downloading ${activeDownloads.size} file${if (activeDownloads.size > 1) "s" else ""}"
                    runningCount > 0 -> "Colab VM Running • $rtLabel"
                    mcp is McpServerState.Running -> "Colab MCP Active • $rtLabel"
                    else -> "Colab VM Connected • $rtLabel"
                }
                val execDetail = when {
                    activeDownloads.isNotEmpty() -> {
                        val current = activeDownloads.first()
                        val pct = current.progressFraction?.let { " (${(it * 100).toInt()}%)" } ?: ""
                        "Transferring ${current.fileName}$pct"
                    }
                    runningCount > 0 -> "Executing $runningCount cell${if (runningCount > 1) "s" else ""} in background"
                    rt is RuntimeSessionState.Connected -> "Kernel idle • VM connection kept alive"
                    else -> "Colab workspace active"
                }
                val body = if (mcpBridgeRequested || mcp is McpServerState.Running) {
                    when (tunnel) {
                        is TunnelState.Connected -> "$execDetail\nTunnel: ${tunnel.publicUrl}"
                        is TunnelState.Starting -> "$execDetail\nTunnel: Connecting to trycloudflare..."
                        is TunnelState.BinaryMissing -> when (mcp) {
                            is McpServerState.Running -> "$execDetail\nLocal: http://127.0.0.1:${mcp.port}/mcp"
                            else -> "Server starting..."
                        }
                        is TunnelState.Error -> "$execDetail\nTunnel retry (${tunnel.message})"
                        TunnelState.Stopped -> when (mcp) {
                            is McpServerState.Running -> "$execDetail\nLocal: http://127.0.0.1:${mcp.port}/mcp"
                            is McpServerState.Error -> "Server error: ${mcp.message}"
                            McpServerState.Stopped -> execDetail
                        }
                    }
                } else {
                    execDetail
                }
                val showTunnelAction = mcp is McpServerState.Running && tunnel !is TunnelState.Stopped
                Triple(title, Pair(body, mcp is McpServerState.Running), showTunnelAction)
            }.collect { payload ->
                payload ?: return@collect
                val (title, bodyAndActions, showTunnelAction) = payload
                val (body, includeMcpActions) = bodyAndActions
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(title, body, includeMcpActions, showTunnelAction))
            }
        }
    }

    private fun updateDownloadProgressNotification(
        allDownloads: List<DownloadTask>,
        activeDownloads: List<DownloadTask>
    ) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openAppIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        if (activeDownloads.isNotEmpty()) {
            val current = activeDownloads.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
                ?: activeDownloads.first()
            val cancelIntent = PendingIntent.getService(
                this,
                11,
                Intent(this, ColabMcpForegroundService::class.java).apply { action = ACTION_CANCEL_DOWNLOADS },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val fraction = current.progressFraction
            val progressPct = fraction?.let { (it * 100).toInt().coerceIn(0, 100) } ?: 0
            val progressText = buildString {
                append(formatByteCount(current.downloadedBytes))
                if (current.totalBytes > 0L) {
                    append(" / ")
                    append(formatByteCount(current.totalBytes))
                    append(" ($progressPct%)")
                }
                if (current.speedBytesPerSec > 0L) {
                    append(" • ")
                    append(formatByteCount(current.speedBytesPerSec))
                    append("/s")
                }
                if (activeDownloads.size > 1) {
                    append(" • +${activeDownloads.size - 1} queued")
                }
            }

            val notif = NotificationCompat.Builder(this, DOWNLOAD_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(current.fileName)
                .setContentText(progressText)
                .setProgress(100, progressPct, fraction == null)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openAppIntent)
                .addAction(0, "Cancel", cancelIntent)
                .build()
            nm.notify(DOWNLOAD_NOTIFICATION_ID, notif)
        } else if (sawActiveDownloads) {
            sawActiveDownloads = false
            val latestFinished = allDownloads.firstOrNull {
                it.status == DownloadStatus.COMPLETED || it.status == DownloadStatus.FAILED
            }
            if (latestFinished != null) {
                val isOk = latestFinished.status == DownloadStatus.COMPLETED
                val notif = NotificationCompat.Builder(this, DOWNLOAD_CHANNEL_ID)
                    .setSmallIcon(
                        if (isOk) android.R.drawable.stat_sys_download_done
                        else android.R.drawable.stat_notify_error
                    )
                    .setContentTitle(if (isOk) "Download complete" else "Download failed")
                    .setContentText(
                        if (isOk) "${latestFinished.fileName} • ${latestFinished.localDisplayPath ?: "Saved"}"
                        else "${latestFinished.fileName}: ${latestFinished.errorMessage ?: "Error"}"
                    )
                    .setAutoCancel(true)
                    .setContentIntent(openAppIntent)
                    .build()
                nm.notify(DOWNLOAD_NOTIFICATION_ID, notif)
            } else {
                nm.cancel(DOWNLOAD_NOTIFICATION_ID)
            }
        }
    }

    private fun formatByteCount(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
        bytes < 1024L * 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    private fun copyEndpointAndToken() {
        serviceScope.launch {
            val prefs = app.preferencesRepository.preferencesFlow.first()
            val tunnel = app.workspaceEngine.tunnelState.value
            val url = if (prefs.mcpTunnelEnabled && tunnel is TunnelState.Connected) {
                tunnel.publicUrl
            } else {
                "http://127.0.0.1:${prefs.mcpPort}/mcp"
            }
            val text = if (prefs.mcpRequireAuth) {
                val token = app.preferencesRepository.ensureBearerToken()
                "URL: $url\nAuthorization: Bearer $token"
            } else {
                "URL: $url\nAuth: No-Auth"
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Colab MCP Endpoint", text))
        }
    }

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(
        title: String,
        body: String,
        includeMcpActions: Boolean,
        includeTunnelRestart: Boolean = true
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val copyIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ColabMcpForegroundService::class.java).apply { action = ACTION_COPY_URL_TOKEN },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val restartIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ColabMcpForegroundService::class.java).apply { action = ACTION_RESTART_TUNNEL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, ColabMcpForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)

        if (includeMcpActions) {
            builder.addAction(0, "Copy URL + Token", copyIntent)
            if (includeTunnelRestart) {
                builder.addAction(0, "Restart Tunnel", restartIntent)
            }
        }
        builder.addAction(0, "Stop", stopIntent)
        return builder.build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val mcpChannel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.mcp_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.mcp_channel_description)
            }
            val downloadChannel = NotificationChannel(
                DOWNLOAD_CHANNEL_ID,
                getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.download_channel_description)
            }
            nm.createNotificationChannel(mcpChannel)
            nm.createNotificationChannel(downloadChannel)
        }
    }
}
